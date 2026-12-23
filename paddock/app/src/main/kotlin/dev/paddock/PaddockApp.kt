package dev.paddock

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.paddock.alerts.Alerts
import dev.paddock.alerts.WatchService
import dev.paddock.data.Settings
import dev.paddock.rex.ClientInfo
import dev.paddock.rex.RexHost
import dev.paddock.security.AppLock
import dev.paddock.security.PhoneKey
import dev.paddock.ssh.PairingCode
import dev.paddock.ssh.SshAddress
import dev.paddock.ssh.SshException
import dev.paddock.ssh.SshLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PaddockApp : Application(), DefaultLifecycleObserver {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings by lazy { Settings(this) }
    val lock by lazy { AppLock(this, settings) }
    val alerts by lazy { Alerts(this, settings, lock) }
    private val http = OkHttpClient.Builder()
        // A device proxy, such as a debugging one, must never see what is typed into a terminal.
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(10, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val mutableHosts = MutableStateFlow<List<RexHost>>(emptyList())
    val hosts: StateFlow<List<RexHost>> = mutableHosts
    private val watches = HashMap<RexHost, Job>()
    private var pause: Job? = null
    private var isConnected = false

    override fun onCreate() {
        super<Application>.onCreate()
        mutableHosts.value = settings.addresses.map(::host)
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch(Dispatchers.Main) { if (isConnected) connect() }
            }
        })
    }

    private val info by lazy { ClientInfo(packageManager.getPackageInfo(packageName, 0).versionName.orEmpty(), Build.MODEL) }

    private fun host(address: String) = connection(address).also { host ->
        watches[host] = scope.launch { alerts.watch(host) }
    }

    /** A computer on the same network is reached through SSH: only the way there differs. */
    private fun connection(address: String): RexHost {
        val ssh = SshAddress.parse(address) ?: return RexHost(address, info, http, scope)
        val link = SshLink(ssh, PhoneKey::load)
        // Finding the computer by each of its addresses in turn can take a while.
        val client = http.newBuilder().socketFactory(link.sockets).connectTimeout(20, TimeUnit.SECONDS)
            // All these computers have the same URL, so with a shared pool one could get another's connection.
            .connectionPool(ConnectionPool()).build()
        return RexHost(address, info, client, scope, url = "http://127.0.0.1", openTimeout = 25.seconds)
    }

    /**
     * Learns to reach the computer that shows [code]. Fails with an [SshException] that says why not.
     * Once begun it runs to the end, because the code is then used up.
     */
    suspend fun pair(code: PairingCode) = scope.async(Dispatchers.IO) {
        val address = SshLink.pair(code, PhoneKey.loadOrCreate(), Build.MODEL)
        withContext(Dispatchers.Main) {
            // Pairing again replaces the computer rather than adding it twice.
            hosts.value.filter { SshAddress.parse(it.address)?.hostKey == address.hostKey }.forEach(::removeHost)
            addHost(address.toString())
        }
    }.await()

    fun addHost(address: String) {
        if (hosts.value.any { it.address == address }) return
        mutableHosts.value += host(address).also { it.start() }
        settings.addresses = hosts.value.map { it.address }
        updateWatching()
    }

    fun removeHost(host: RexHost) {
        host.stop()
        watches.remove(host)?.cancel()
        alerts.forget(host)
        mutableHosts.value -= host
        settings.addresses = hosts.value.map { it.address }
        updateWatching()
    }

    /** Connects to every computer, or tries again at once where that failed. */
    fun connect() {
        isConnected = true
        hosts.value.forEach { it.start() }
    }

    /** Starts or stops staying connected in the background. Call it while the app is on screen. */
    fun updateWatching() {
        val service = Intent(this, WatchService::class.java)
        if (shouldWatch) ContextCompat.startForegroundService(this, service) else stopService(service)
    }

    private val shouldWatch get() = hosts.value.isNotEmpty() && alerts.isWanted

    override fun onStart(owner: LifecycleOwner) {
        pause?.cancel()
        hosts.value.forEach { it.longestWait = ON_SCREEN_WAIT }
        connect()
        updateWatching()
    }

    override fun onStop(owner: LifecycleOwner) {
        lock.onLeave()
        // A computer that is off, or on another network, isn't worth a try every minute in a pocket.
        // Joining a network tries at once in any case.
        hosts.value.forEach { it.longestWait = AWAY_WAIT }
        pauseIfAway()
    }

    /** Disconnects in a while if the app is off screen and has nothing to watch for. */
    fun pauseIfAway() {
        scope.launch(Dispatchers.Main) {
            pause?.cancel()
            pause = launch {
                delay(30.seconds)
                if (shouldWatch || ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                isConnected = false
                hosts.value.forEach { it.stop() }
            }
        }
    }

    private companion object {
        val ON_SCREEN_WAIT = 15.seconds
        val AWAY_WAIT = 5.minutes
    }
}
