package dev.paddock.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.JSchHostKeyException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import javax.net.SocketFactory

/** Why a computer on the network can't be used. */
sealed class SshException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Nothing answered: another network, or the computer is asleep or off. */
class NotFoundException(cause: Throwable?) : SshException("the computer can't be found on this network", cause)

/** Something answered that isn't the computer that was paired. */
class WrongComputerException : SshException("another computer answered")

/** The computer doesn't know this device's key, or no longer. */
class NotPairedException : SshException("the computer doesn't know this device")

/** This device lost the key it was paired with. */
class KeyLostException(cause: Throwable? = null) : SshException("this device's key can't be used", cause)

/**
 * A way to the Rex server on a computer, through SSH. It hands out sockets that all share one login.
 * What the login may do is up to the computer: `scripts/pair.sh` lets it reach Rex and nothing else.
 * [key] is asked for at every login, and returns null if this device has lost it.
 */
class SshLink(private val address: SshAddress, private val key: () -> EcKey?) {
    /** A login and how many sockets use it. */
    private class Login(val session: Session) {
        var users = 0
    }

    /** One at a time may log in, which takes a while. Nothing else waits for it. */
    private val loggingIn = Any()

    /** Guarded by this link's own lock, which is never held during network work. */
    private var current: Login? = null

    /** Where the computer answered last, to try first. */
    @Volatile
    private var found: String? = null

    val sockets: SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = SshSocket(this@SshLink)
        override fun createSocket(host: String?, port: Int) = connected()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = connected()
        override fun createSocket(host: InetAddress?, port: Int) = connected()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int) = connected()
        private fun connected(): Socket = SshSocket(this@SshLink).apply { connect(null) }
    }

    /** A way to Rex. [close] returns at once, whatever the network does. */
    internal class Lease(val channel: ChannelExec, private val leave: () -> Unit) {
        fun close() = background.execute {
            channel.disconnect()
            leave()
        }
    }

    internal fun open(): Lease {
        repeat(2) {
            val login = join()
            try {
                return Lease(login.session.channel()) { leave(login) }
            } catch (e: JSchException) {
                // A login the network dropped looks alive until it is used.
                retire(login)
                leave(login)
                if (it == 1) throw NotFoundException(e)
            }
        }
        error("unreachable")
    }

    private fun join(): Login = synchronized(loggingIn) {
        synchronized(this) { current?.takeIf { it.session.isConnected }?.also { it.users++ } } ?: run {
            val key = key() ?: throw KeyLostException()
            val session = login(address, key, found)
            found = session.host
            Login(session).also {
                it.users = 1
                synchronized(this) { current = it }
            }
        }
    }

    private fun retire(login: Login) = synchronized(this) { if (current === login) current = null }

    /** Logs out once the last socket of [login] has closed. */
    private fun leave(login: Login) {
        val isLast = synchronized(this) {
            (--login.users == 0).also { if (it && current === login) current = null }
        }
        if (isLast) login.session.disconnect()
    }

    companion object {
        /** Has the computer learn [key] with the one-time login in [code]. Returns the address to use from now on. */
        fun pair(code: PairingCode, key: EcKey, deviceName: String): SshAddress {
            val session = login(code.address, code.key, null)
            try {
                val channel = session.channel()
                val answer = channel.inputStream.bufferedReader()
                val name = deviceName.map { if (it.isLetterOrDigit() && it.code < 128 || it in "._-") it else '-' }.joinToString("").take(40)
                channel.outputStream.run {
                    write("${key.publicLine} $name\n".encodeToByteArray())
                    flush()
                }
                if (answer.readLine() != "ok") throw NotPairedException()
                return code.address
            } catch (e: JSchException) {
                throw NotFoundException(e)
            } catch (e: SshException) {
                throw e
            } catch (e: IOException) {
                throw NotFoundException(e)
            } finally {
                session.disconnect()
            }
        }

        private val background = Executors.newCachedThreadPool { task -> Thread(task, "ssh").apply { isDaemon = true } }

        private fun login(address: SshAddress, key: EcKey, found: String?): Session {
            var problem: SshException? = null
            val name = address.hosts.first()
            val hosts = sequence {
                found?.let { yield(it) }
                yield(name)
                yieldAll(LocalName.find(name))
                yieldAll(address.hosts.drop(1))
            }
            for (host in hosts.distinct()) {
                try {
                    return login(address, host, key)
                } catch (e: SshException) {
                    // The more telling reason wins: an old address may by now be someone else's or no one's.
                    if (problem == null || e is NotPairedException) problem = e
                }
            }
            throw problem ?: NotFoundException(null)
        }

        private fun login(address: SshAddress, host: String, key: EcKey): Session {
            val jsch = JSch()
            jsch.hostKeyRepository = PinnedKey(address.hostKey)
            jsch.addIdentity(key.identity(), null)
            val session = jsch.getSession(address.user, host, address.port)
            // One modern choice of each. All are in Android itself, and in every OpenSSH.
            session.setConfig("kex", "ecdh-sha2-nistp256")
            session.setConfig("server_host_key", EcKey.ALGORITHM)
            session.setConfig("PubkeyAcceptedAlgorithms", EcKey.ALGORITHM)
            session.setConfig("PreferredAuthentications", "publickey")
            session.setConfig("StrictHostKeyChecking", "yes")
            session.setServerAliveInterval(ALIVE_MILLIS)
            session.serverAliveCountMax = 2
            session.setDaemonThread(true)
            try {
                session.connect(CONNECT_MILLIS)
                return session
            } catch (e: JSchHostKeyException) {
                throw WrongComputerException()
            } catch (e: JSchException) {
                throw if (e.message.orEmpty().startsWith("Auth")) NotPairedException() else NotFoundException(e)
            }
        }

        /** The computer runs its own command for this key, whatever is asked for. */
        private fun Session.channel(): ChannelExec = (openChannel("exec") as ChannelExec).apply {
            setCommand("rex")
            // The streams have to exist before the first bytes arrive.
            inputStream
            outputStream
            connect(CONNECT_MILLIS)
        }

        private const val CONNECT_MILLIS = 4_000
        private const val ALIVE_MILLIS = 15_000
    }
}

/** Trusts one host key, the one that came with the pairing code. */
private class PinnedKey(private val sha256: String) : HostKeyRepository {
    override fun check(host: String?, key: ByteArray): Int {
        val actual = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))
        return if (actual == sha256) HostKeyRepository.OK else HostKeyRepository.CHANGED
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID() = "pairing"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

/** A socket whose other end is the Rex server, whatever address it is told to connect to. */
private class SshSocket(private val link: SshLink) : Socket() {
    private var lease: SshLink.Lease? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var isClosed = false

    override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        val lease = link.open()
        synchronized(this) {
            if (!isClosed) {
                this.lease = lease
                input = lease.channel.inputStream
                output = lease.channel.outputStream
                return
            }
        }
        lease.close()
        throw SocketException("closed")
    }

    override fun getInputStream(): InputStream = input ?: throw SocketException("not connected")
    override fun getOutputStream(): OutputStream = output ?: throw SocketException("not connected")
    override fun isConnected() = lease != null
    override fun isClosed() = isClosed

    override fun close() {
        val lease = synchronized(this) {
            if (isClosed) return
            isClosed = true
            lease
        }
        lease?.close()
    }

    // There is no real socket behind this one to pass these on to.
    override fun setSoTimeout(timeout: Int) = Unit
    override fun getSoTimeout() = 0
    override fun setTcpNoDelay(on: Boolean) = Unit
    override fun setKeepAlive(on: Boolean) = Unit
    override fun shutdownInput() = Unit
    override fun shutdownOutput() = Unit
}
