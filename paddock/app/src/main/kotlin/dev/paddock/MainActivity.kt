package dev.paddock

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import android.provider.Settings.EXTRA_APP_PACKAGE
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import dev.paddock.alerts.Alerts
import dev.paddock.alerts.PaneAddress
import dev.paddock.rex.PaneId
import dev.paddock.rex.RexCallException
import dev.paddock.rex.RexHost
import dev.paddock.ssh.SshException
import dev.paddock.terminal.Term
import dev.paddock.ui.AddHostSheet
import dev.paddock.ui.GridScreen
import dev.paddock.ui.KeysScreen
import dev.paddock.ui.LockScreen
import dev.paddock.ui.NewSessionDialog
import dev.paddock.ui.PaddockTheme
import dev.paddock.ui.SessionsScreen
import dev.paddock.ui.SettingsScreen
import dev.paddock.ui.TerminalScreen
import dev.paddock.ui.ThemeScreen
import dev.paddock.ui.explain
import dev.paddock.ui.isDark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private sealed interface Place {
    data object Sessions : Place
    data object Settings : Place
    data object Keys : Place
    data class Theme(val isDark: Boolean) : Place
    data class Terminal(val host: RexHost, val pane: PaneId, val reply: Boolean = false) : Place
    data class Grid(val from: Terminal) : Place

    /** Where Back leads. */
    val parent: Place
        get() = when (this) {
            is Grid -> from
            Keys, is Theme -> Settings
            else -> Sessions
        }
}

private val draftSaver = mapSaver<SnapshotStateMap<String, String>>(
    save = { it.toMap() },
    restore = { saved -> mutableStateMapOf(*saved.map { (block, text) -> block to text as String }.toTypedArray()) },
)

class MainActivity : ComponentActivity() {
    private val app get() = application as PaddockApp

    /** The notification that was tapped. */
    private val tapped = MutableStateFlow<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) tapped.value = intent
        setContent { PaddockTheme(app.settings) { Content() } }
    }

    override fun onStart() {
        // Before the screens hear of it, so that none acts behind the lock.
        app.lock.onReturn()
        super.onStart()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        tapped.value = intent
    }

    @Composable
    private fun Content() {
        var place by remember { mutableStateOf<Place>(Place.Sessions) }
        val isLocked = app.lock.isClosed
        val isTerminal = !isLocked && (place is Place.Terminal || place is Place.Grid)
        BarIcons(isLight = if (isTerminal) Term.isDark else app.settings.isDark())

        val intent by tapped.collectAsState()
        LaunchedEffect(intent) {
            val address = intent?.let(PaneAddress::from) ?: return@LaunchedEffect
            val host = app.hosts.value.firstOrNull { it.address == address.host } ?: return@LaunchedEffect
            place = Place.Terminal(host, address.pane, intent?.getBooleanExtra(Alerts.REPLY, false) == true)
            tapped.value = null
        }
        // Messages not sent yet outlive the terminal screen: the lock and other tabs replace it.
        val drafts = rememberSaveable(saver = draftSaver) { mutableStateMapOf() }
        HideFromRecents()
        if (isLocked) LockScreen(app.lock) else Unlocked(place, drafts) { place = it }
    }

    /** The app switcher's picture would show the terminal without asking for the lock. */
    @Composable
    private fun HideFromRecents() {
        val isOn = app.lock.isOn
        LaunchedEffect(isOn) {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> setRecentsScreenshotEnabled(!isOn)
                // Older versions have only this, which rules out screenshots as well.
                isOn -> window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else -> window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    @Composable
    private fun BarIcons(isLight: Boolean) {
        // The system resets the icons on every configuration change, such as a rotation.
        val configuration = LocalConfiguration.current
        LaunchedEffect(isLight, configuration) {
            WindowCompat.getInsetsController(window, window.decorView).run {
                isAppearanceLightStatusBars = !isLight
                isAppearanceLightNavigationBars = !isLight
            }
        }
    }

    @Composable
    private fun Unlocked(place: Place, drafts: MutableMap<String, String>, go: (Place) -> Unit) {
        val hosts by app.hosts.collectAsState()
        var isAdding by remember { mutableStateOf(false) }
        var newSessionOn by remember { mutableStateOf(emptyList<RexHost>()) }
        var undo by remember { mutableStateOf<Job?>(null) }
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        val askForAlerts = rememberLauncherForActivityResult(RequestPermission()) { app.updateWatching() }

        fun run(action: suspend () -> Unit): Job {
            return scope.launch {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    snackbar.showSnackbar((e as? RexCallException)?.error?.message ?: "The computer can't be reached.")
                }
            }
        }

        fun newTab(host: RexHost, session: String, from: PaneId? = null) {
            run { go(Place.Terminal(host, host.newTab(session, host.state.value.panes[from?.block]?.process?.cwd))) }
        }

        fun offerUndo(host: RexHost, what: String) {
            // Rex reopens what was closed last, so only the last offer may stand.
            undo?.cancel()
            undo = run {
                if (snackbar.showSnackbar("Closed $what", "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                    host.undoClose()?.let { go(Place.Terminal(host, it)) }
                }
            }
        }

        BackHandler(place != Place.Sessions) { go(place.parent) }
        Box {
            when (place) {
                Place.Sessions -> SessionsScreen(
                    hosts,
                    onOpen = { host, pane, reply -> go(Place.Terminal(host, pane, reply)) },
                    onNewSession = { connected ->
                        newSessionOn = connected
                        if (connected.isEmpty()) scope.launch { snackbar.showSnackbar("No computer is connected.") }
                    },
                    onNewTab = { host, session -> newTab(host, session) },
                    onAddHost = { isAdding = true },
                    onSettings = { go(Place.Settings) },
                )
                Place.Settings -> SettingsScreen(
                    app,
                    onBack = { go(place.parent) },
                    onAddHost = { isAdding = true },
                    onTheme = { go(Place.Theme(it)) },
                    onKeys = { go(Place.Keys) },
                    // Once refused, the permission can only be given in the system's settings.
                    onAlerts = { startActivity(Intent(ACTION_APP_NOTIFICATION_SETTINGS).putExtra(EXTRA_APP_PACKAGE, packageName)) },
                )
                Place.Keys -> KeysScreen(app.settings) { go(place.parent) }
                is Place.Theme -> ThemeScreen(app.settings, place.isDark) { go(place.parent) }
                is Place.Terminal -> key(place.host, place.pane) {
                    TerminalScreen(
                        app, place.host, place.pane, place.reply, drafts,
                        onBack = { go(place.parent) },
                        onGrid = { go(Place.Grid(place)) },
                        onSwitch = { go(Place.Terminal(place.host, it)) },
                        onNewTab = { newTab(place.host, place.pane.session, place.pane) },
                        onClosed = { what -> offerUndo(place.host, what) },
                        run = { run(it) },
                    )
                }
                is Place.Grid -> GridScreen(
                    place.from.host, place.from.pane,
                    onBack = { go(if (place.from.pane in place.from.host.state.value) place.parent else Place.Sessions) },
                    onOpen = { go(Place.Terminal(place.from.host, it)) },
                    onNewTab = { newTab(place.from.host, place.from.pane.session, place.from.pane) },
                    onClosed = { what -> offerUndo(place.from.host, what) },
                    run = { run(it) },
                )
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 72.dp))
        }
        fun askOnce() {
            if (!app.alerts.isAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askForAlerts.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (isAdding) AddHostSheet(
            app.lock.isAvailable, { isAdding = false },
            onPair = { code ->
                try {
                    app.pair(code)
                    askOnce()
                    null
                } catch (e: SshException) {
                    e.explain()
                }
            },
            onAdd = { address ->
                app.addHost(address)
                askOnce()
            },
        )
        if (newSessionOn.isNotEmpty()) NewSessionDialog(newSessionOn, { newSessionOn = emptyList() }) { host, name ->
            run { go(Place.Terminal(host, host.newSession(name))) }
        }
    }
}
