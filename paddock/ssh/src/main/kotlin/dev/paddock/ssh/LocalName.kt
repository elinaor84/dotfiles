package dev.paddock.ssh

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.nio.ByteBuffer
import kotlin.random.Random

/**
 * Asks every network this device is on who has a `.local` name. The system does that too, but Android
 * not while its own network is mobile data, as when the computer uses this device's hotspot.
 */
internal object LocalName {
    private const val WAIT_MILLIS = 1_200
    private val everyone = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 251.toByte())), 5353)

    /** The addresses that answered. They may be anyone's: the login checks who it is. */
    fun find(name: String): List<String> {
        if (!name.endsWith(".local", ignoreCase = true)) return emptyList()
        val id = Random.nextInt(1, 0xFFFF)
        val query = query(id, name)
        val sockets = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().mapNotNull { network -> ask(network, query) }
        try {
            val until = System.nanoTime() + WAIT_MILLIS * 1_000_000L
            while (System.nanoTime() < until) {
                for (socket in sockets) {
                    val packet = DatagramPacket(ByteArray(1500), 1500)
                    try {
                        socket.receive(packet)
                    } catch (_: IOException) {
                        continue
                    }
                    val found = addresses(id, packet.data.copyOf(packet.length))
                    if (found.isNotEmpty()) return found
                }
                if (sockets.isEmpty()) return emptyList()
            }
        } finally {
            sockets.forEach { it.close() }
        }
        return emptyList()
    }

    private fun ask(network: NetworkInterface, query: ByteArray): MulticastSocket? = try {
        val own = network.inetAddresses.toList().firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
        if (own == null || !network.isUp || network.isLoopback) {
            null
        } else {
            MulticastSocket(InetSocketAddress(own, 0)).apply {
                networkInterface = network
                soTimeout = 100
                send(DatagramPacket(query, query.size, everyone))
            }
        }
    } catch (_: IOException) {
        null
    }

    /** One question, for the IPv4 address of [name]. From a port of its own, so the answer comes straight back. */
    internal fun query(id: Int, name: String): ByteArray = ByteArrayOutputStream().apply {
        write(ByteBuffer.allocate(12).putShort(id.toShort()).putShort(0).putShort(1).array())
        for (label in name.split('.')) label.encodeToByteArray().let { write(it.size); write(it) }
        write(byteArrayOf(0, 0, 1, 0, 1))
    }.toByteArray()

    /** The IPv4 addresses in an answer to question [id]. */
    internal fun addresses(id: Int, answer: ByteArray): List<String> {
        val input = ByteBuffer.wrap(answer)
        fun skipName() {
            while (true) {
                val length = input.get().toInt() and 0xFF
                if (length == 0) return
                if (length >= 0xC0) {
                    input.get()
                    return
                }
                input.position(input.position() + length)
            }
        }
        return runCatching {
            if (input.getShort().toInt() and 0xFFFF != id || input.getShort() >= 0) return emptyList()
            val questions = input.getShort().toInt()
            val answers = input.getShort().toInt()
            input.position(12)
            repeat(questions) {
                skipName()
                input.getInt()
            }
            buildList {
                repeat(answers) {
                    skipName()
                    val type = input.getShort().toInt()
                    input.position(input.position() + 6)
                    val data = ByteArray(input.getShort().toInt() and 0xFFFF).also(input::get)
                    if (type == 1 && data.size == 4) add(InetAddress.getByAddress(data).hostAddress)
                }
            }
        }.getOrDefault(emptyList())
    }
}
