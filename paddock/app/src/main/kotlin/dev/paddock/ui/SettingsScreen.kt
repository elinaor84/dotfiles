package dev.paddock.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.paddock.PaddockApp
import dev.paddock.data.Appearance
import dev.paddock.data.BarKey
import dev.paddock.data.Settings
import dev.paddock.data.TerminalFont
import dev.paddock.terminal.Term
import dev.paddock.terminal.TerminalColors
import io.github.xchacha20_poly1305.libghostty.extras.GhosttyThemeStore
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(app: PaddockApp, onBack: () -> Unit, onAddHost: () -> Unit, onTheme: (isDark: Boolean) -> Unit, onKeys: () -> Unit, onAlerts: () -> Unit) {
    val hosts by app.hosts.collectAsState()
    val settings = app.settings
    Page("Settings", onBack) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
            Section("Computers") {
                for (host in hosts) Line(host.name) {
                    IconButton({ app.removeHost(host) }) { Icon(Icons.Default.Delete, "Remove ${host.name}") }
                }
                TextButton(onAddHost) { Text("Add a computer") }
            }
            Section("Look") {
                Choice(Appearance.entries, settings.appearance, Appearance::label) { settings.appearance = it }
                Line("Theme when light", settings.lightTheme, { onTheme(false) })
                Line("Theme when dark", settings.darkTheme, { onTheme(true) })
                Choice(TerminalFont.entries, settings.font, TerminalFont::label) { settings.font = it }
                Text("Font size: ${settings.fontSize.roundToInt()}", Modifier.padding(top = 10.dp))
                Slider(settings.fontSize, { settings.fontSize = it.roundToInt().toFloat() }, valueRange = 8f..24f, steps = 15)
                Sample(Term, settings.fontSize)
            }
            Section("Keyboard") {
                Line("Key bar", "${settings.keys.size} keys", onKeys)
                Toggle("Vibrate on press", settings.keyHaptics) { settings.keyHaptics = it }
                Toggle("Correct messages to agents", settings.autocorrect) { settings.autocorrect = it }
                Note("Commands to a shell are never corrected.")
            }
            Section("Notifications") {
                if (!app.alerts.isAllowed) TextButton(onAlerts) { Text("Allow notifications") }
                Toggle("A program needs you", settings.alertNeedsYou) { settings.alertNeedsYou = it; app.updateWatching() }
                Toggle("A program finished or failed", settings.alertFinished) { settings.alertFinished = it; app.updateWatching() }
                Note("While either is on, the app stays connected in the background.")
            }
            Section("Security") { LockSetting(app) }
        }
    }
}

@Composable
private fun LockSetting(app: PaddockApp) {
    val activity = LocalActivity.current as ComponentActivity
    val scope = rememberCoroutineScope()
    val lock = app.lock
    Toggle("App lock", lock.isAvailable && (app.settings.appLock || lock.isRequired), isEnabled = lock.isAvailable && !lock.isRequired) { isOn ->
        // Whoever holds the phone must not be able to switch it off and walk away with the shell.
        if (isOn) app.settings.appLock = true else scope.launch { if (lock.authenticate(activity, "Turn off the app lock")) app.settings.appLock = false }
    }
    Note(
        when {
            !lock.isAvailable -> "This device has no screen lock, so there is nothing to ask for."
            lock.isRequired -> "Always on while a computer is added over Wi-Fi or Tailscale."
            else -> "Asks for your fingerprint, face or screen lock after a minute away."
        },
    )
}

/** Picks the terminal theme for light or dark appearance. */
@Composable
fun ThemeScreen(settings: Settings, isDark: Boolean, onBack: () -> Unit) {
    val chosen = if (isDark) settings.darkTheme else settings.lightTheme
    val names = remember { (GhosttyThemeStore.listThemes(true) + GhosttyThemeStore.listThemes(false)).distinct().sortedBy { it.lowercase() } }
    var query by remember { mutableStateOf("") }
    val shown = names.filter { it.contains(query.trim(), ignoreCase = true) }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { list.scrollToItem((names.indexOf(chosen) - 2).coerceAtLeast(0)) }
    Page(if (isDark) "Theme when dark" else "Theme when light", onBack) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), placeholder = { Text("Search ${names.size} themes") }, singleLine = true, shape = RoundedCornerShape(16.dp))
        LazyColumn(Modifier.weight(1f).padding(top = 8.dp), list) {
            items(shown, { it }) { name ->
                val colors = remember(name) { TerminalColors.named(name) }
                Column(Modifier.clickable { if (isDark) settings.darkTheme = name else settings.lightTheme = name }.padding(16.dp, 7.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onBackground)
                        if (name == chosen) Icon(Icons.Default.Check, "Chosen", tint = MaterialTheme.colorScheme.primary)
                    }
                    Sample(colors, 12f)
                }
            }
        }
    }
}

/** Chooses which keys the bar shows, and in what order. */
@Composable
fun KeysScreen(settings: Settings, onBack: () -> Unit) = Page("Key bar", onBack) {
    val keys = settings.keys
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        fun move(from: Int, to: Int) {
            settings.keys = keys.toMutableList().apply { add(to, removeAt(from)) }
        }
        Section("Shown, left to right") {
            keys.forEachIndexed { index, key ->
                KeyLine(key) {
                    IconButton({ move(index, index - 1) }, enabled = index > 0) { Icon(Icons.Default.KeyboardArrowUp, "Move ${key.title} left") }
                    IconButton({ move(index, index + 1) }, enabled = index < keys.lastIndex) { Icon(Icons.Default.KeyboardArrowDown, "Move ${key.title} right") }
                    IconButton({ settings.keys = keys - key }) { Icon(Icons.Default.Close, "Hide ${key.title}") }
                }
            }
            TextButton({ settings.keys = BarKey.defaults }, enabled = keys != BarKey.defaults) { Text("Back to the usual keys") }
        }
        Section("Hidden") {
            for (key in BarKey.entries - keys.toSet()) KeyLine(key) {
                IconButton({ settings.keys = keys + key }) { Icon(Icons.Default.Add, "Show ${key.title}") }
            }
        }
    }
}

@Composable
private fun KeyLine(key: BarKey, actions: @Composable () -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    KeyCap(key, 52.dp)
    Text(key.title, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
    Row { actions() }
}

/** A line of terminal in [colors]. */
@Composable
private fun Sample(colors: TerminalColors, size: Float) = Text(
    buildAnnotatedString {
        listOf(2 to "~/code ", 4 to "main ", 3 to "$ ", null to "git push ", 1 to "error ", 5 to "fix ", 6 to "done").forEach { (color, text) ->
            withStyle(SpanStyle(color?.let { colors.ansi[it] } ?: colors.text)) { append(text) }
        }
    },
    Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(12.dp)).background(colors.background).padding(14.dp, 10.dp),
    fontSize = size.sp, fontFamily = LocalTerminalFont.current, maxLines = 1,
)

@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().imePadding()) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = MaterialTheme.colorScheme.onBackground) }
            Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        }
        content()
    }

@Composable
private fun <T> Choice(options: List<T>, chosen: T, label: (T) -> String, onChoose: (T) -> Unit) =
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        options.forEachIndexed { index, option ->
            SegmentedButton(option == chosen, { onChoose(option) }, SegmentedButtonDefaults.itemShape(index, options.size), icon = {}) { Text(label(option), maxLines = 1) }
        }
    }

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, Modifier.padding(start = 24.dp, top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp, 10.dp)) { content() }
}

@Composable
private fun Line(title: String, value: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
        Text(value, color = MaterialTheme.colorScheme.primary)
    }

@Composable
private fun Line(title: String, action: @Composable () -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
    action()
}

@Composable
private fun Toggle(title: String, isOn: Boolean, isEnabled: Boolean = true, onChange: (Boolean) -> Unit) = Line(title) { Switch(isOn, onChange, enabled = isEnabled) }

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
