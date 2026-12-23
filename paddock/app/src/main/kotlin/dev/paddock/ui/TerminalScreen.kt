package dev.paddock.ui

import android.text.InputType
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.paddock.PaddockApp
import dev.paddock.rex.HostState
import dev.paddock.rex.PaneId
import dev.paddock.rex.ProgramState
import dev.paddock.rex.RexHost
import dev.paddock.terminal.OpenTerminal
import dev.paddock.terminal.Term
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyDialogs
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyJumpToBottomButton
import io.github.xchacha20_poly1305.libghostty.compose.GhosttyTerminal
import io.github.xchacha20_poly1305.libghostty.compose.rememberGhosttyExtraKeysState
import io.github.xchacha20_poly1305.libghostty.compose.rememberGhosttyTerminalState
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TerminalScreen(
    app: PaddockApp,
    host: RexHost,
    pane: PaneId,
    reply: Boolean,
    /** Messages not sent yet, by pane. */
    drafts: MutableMap<String, String>,
    onBack: () -> Unit,
    onGrid: () -> Unit,
    onSwitch: (PaneId) -> Unit,
    onNewTab: () -> Unit,
    onClosed: (what: String) -> Unit,
    run: (suspend () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val terminal = remember { OpenTerminal(context, host, pane) }
    DisposableEffect(terminal) {
        val job = app.scope.launch { terminal.run() }
        onDispose {
            app.scope.launch {
                job.cancelAndJoin()
                terminal.close()
            }
        }
    }
    LifecycleStartEffect(terminal) {
        app.alerts.visible = pane
        // The lock takes this screen away a moment later. Until then it must not claim the terminal.
        if (!app.lock.isClosed) terminal.show(true)
        onStopOrDispose {
            app.alerts.visible = null
            terminal.show(false)
        }
    }
    val state by host.state.collectAsState()
    val phase by terminal.phase.collectAsState()
    val session = state.session(pane.session)
    val view = rememberGhosttyTerminalState()
    val sticky = rememberGhosttyExtraKeysState()
    view.stickyModifiers = sticky
    // A new pane takes a moment to show up in the list, so it counts as closed only once it was there.
    var wasListed by remember { mutableStateOf(false) }
    val isListed = pane in state
    LaunchedEffect(phase, isListed) {
        if (phase == OpenTerminal.Phase.Closed || (wasListed && !isListed)) onBack()
        wasListed = isListed
    }

    Column(Modifier.fillMaxSize().background(Term.background).statusBarsPadding()) {
        val shown = state.panes[pane.block]
        Header(shown.program(), state.nameOf(pane), listOfNotNull(session?.label, shown.folder().ifEmpty { null }).joinToString(" · "), onBack, onGrid) { close ->
            PaneMenu(host, pane, state, close, onClosed, run)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(bottom = 8.dp), Arrangement.spacedBy(7.dp)) {
            for (block in session?.terminals.orEmpty()) {
                val other = PaneId(pane.session, block.id)
                val selected = other == pane
                val isBlocked = state.panes[block.id]?.status?.state == ProgramState.BLOCKED
                Chip(selected, { onSwitch(other) }) {
                    Text(state.nameOf(other) + if (isBlocked) " ●" else "", color = if (selected) Term.background else Term.text, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else null)
                }
            }
            Chip(false, onNewTab) { Icon(Icons.Default.Add, "New tab", Modifier.size(17.dp), Term.text) }
        }
        Column(Modifier.weight(1f).imePadding()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                GhosttyTerminal(
                    session = terminal.session,
                    modifier = Modifier.fillMaxSize(),
                    state = view,
                    theme = Term.theme,
                    darkColorScheme = Term.isDark,
                    fontFamily = LocalTerminalFont.current,
                    fontSize = app.settings.fontSize.sp,
                    focusOnAttach = false,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    onFontSizeChanged = { app.settings.fontSize = it.value },
                )
                GhosttyJumpToBottomButton(view, Modifier.align(Alignment.BottomEnd).padding(12.dp))
                // A short wait isn't worth a word.
                var isWaiting by remember { mutableStateOf(false) }
                LaunchedEffect(phase) {
                    if (phase != OpenTerminal.Phase.Live) delay(400)
                    isWaiting = phase != OpenTerminal.Phase.Live
                }
                if (isWaiting) {
                    Text(
                        if (phase == OpenTerminal.Phase.Opening) "Opening…" else "Reconnecting…",
                        Modifier.align(Alignment.TopCenter).padding(12.dp).clip(CircleShape).background(Term.key).padding(14.dp, 7.dp),
                        color = Term.text, fontSize = 13.sp,
                    )
                }
                val owner = session?.terminals.orEmpty().firstOrNull { it.id == pane.block }?.owner
                val isElsewhere = phase == OpenTerminal.Phase.Live && owner != null && owner != state.clientId
                var showTaken by remember { mutableStateOf(false) }
                LaunchedEffect(isElsewhere) {
                    if (isElsewhere) delay(1500)
                    showTaken = isElsewhere
                }
                if (showTaken) Taken(Modifier.align(Alignment.Center)) { run { terminal.take() } }
            }
            KeyBar(app.settings, view, sticky)
            Composer(terminal, phase == OpenTerminal.Phase.Live, isMessage = shown.takesMessages(), app.settings.autocorrect, reply, drafts[pane.block].orEmpty()) { drafts[pane.block] = it }
        }
        GhosttyDialogs(view)
    }
}

@Composable
private fun Header(program: Program, name: String, place: String, onBack: () -> Unit, onGrid: () -> Unit, menu: @Composable (close: () -> Unit) -> Unit) {
    var isMenuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Term.text) }
        ProgramIcon(program)
        Column(Modifier.weight(1f)) {
            Text(name, color = Term.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(place, color = Term.dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onGrid, Modifier.semantics { contentDescription = "All panes" }) { GridIcon(Term.text) }
        Box {
            IconButton({ isMenuOpen = true }) { Icon(Icons.Default.MoreVert, "More", tint = Term.text) }
            if (isMenuOpen) menu { isMenuOpen = false }
        }
    }
}

private enum class PaneDialog { RENAME_TAB, RENAME_SESSION, CLOSE_SESSION }

@Composable
private fun PaneMenu(host: RexHost, pane: PaneId, state: HostState, close: () -> Unit, onClosed: (String) -> Unit, run: (suspend () -> Unit) -> Unit) {
    val window = state.session(pane.session)?.windowOf(pane.block)
    val isZoomed = window?.zoomedBlockId == pane.block
    var dialog by remember { mutableStateOf<PaneDialog?>(null) }
    DropdownMenu(dialog == null, close) {
        @Composable fun item(label: String, action: suspend () -> Unit) = DropdownMenuItem({ Text(label) }, { close(); run(action) })
        item("Split right") { host.split(pane, "horizontal") }
        item("Split down") { host.split(pane, "vertical") }
        if ((window?.terminals?.size ?: 0) > 1) item(if (isZoomed) "Show all splits on the computer" else "Zoom on the computer") { host.zoom(pane, !isZoomed) }
        item("Clear") { host.clear(pane) }
        DropdownMenuItem({ Text("Rename tab") }, { dialog = PaneDialog.RENAME_TAB })
        DropdownMenuItem({ Text("Rename session") }, { dialog = PaneDialog.RENAME_SESSION })
        item("Close pane") {
            val name = state.nameOf(pane)
            host.closePane(pane)
            onClosed(name)
        }
        DropdownMenuItem({ Text("Close session") }, { dialog = PaneDialog.CLOSE_SESSION })
    }
    when (dialog) {
        PaneDialog.RENAME_TAB -> NameDialog("Rename tab", window?.name.orEmpty(), "Rename", close) { name -> run { host.renameTab(pane, name) } }
        PaneDialog.RENAME_SESSION -> RenameSession(host, pane.session, close, run)
        PaneDialog.CLOSE_SESSION -> CloseSession(host, pane.session, close, onClosed, run)
        null -> Unit
    }
}

@Composable
private fun Chip(selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) =
    Box(Modifier.clip(RoundedCornerShape(12.dp)).background(if (selected) Term.text else Term.key).clickable(onClick = onClick).height(32.dp).padding(horizontal = 12.dp), Alignment.Center) { content() }

@Composable
private fun Taken(modifier: Modifier, onClaim: () -> Unit) =
    Column(modifier.padding(32.dp).clip(RoundedCornerShape(22.dp)).background(Term.key).padding(22.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        Text("Another device is using this terminal, so its size fits that screen.", color = Term.text)
        Button(onClaim) { Text("Use it here") }
    }

@Composable
private fun Composer(terminal: OpenTerminal, isLive: Boolean, isMessage: Boolean, autocorrect: Boolean, reply: Boolean, text: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val canSend = isLive && text.isNotEmpty()
    val isProse = isMessage && autocorrect
    fun send() {
        if (!canSend) return
        onChange("")
        scope.launch { if (!terminal.send(text)) onChange(text) }
    }
    if (reply) LaunchedEffect(Unit) { focus.requestFocus() }
    Row(Modifier.fillMaxWidth().background(Term.bar).navigationBarsPadding().padding(12.dp, 6.dp), Arrangement.spacedBy(9.dp), Alignment.Bottom) {
        Box(Modifier.weight(1f)) {
            TypedAsIs(isOn = !isProse) {
                BasicTextField(
                    text, onChange,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Term.key).padding(18.dp, 13.dp).focusRequester(focus)
                        // Enter runs a command. In a message to an agent it starts a new line.
                        .onPreviewKeyEvent { event ->
                            val isEnter = !isMessage && event.key == Key.Enter
                            if (isEnter && event.type == KeyEventType.KeyDown) send()
                            isEnter
                        },
                    keyboardOptions = if (isProse) KeyboardOptions(KeyboardCapitalization.Sentences, autoCorrectEnabled = true) else KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
                    textStyle = TextStyle(Term.text, 15.sp), cursorBrush = SolidColor(Term.accent), maxLines = 5,
                    decorationBox = { field -> Box { if (text.isEmpty()) Text("Type a message", color = Term.dim, fontSize = 15.sp); field() } },
                )
            }
        }
        Box(
            Modifier.size(46.dp).clip(CircleShape).background(if (canSend) Term.accent else Term.key).clickable(enabled = canSend) { send() },
            Alignment.Center,
        ) { Icon(Icons.Default.KeyboardArrowUp, "Send", tint = if (canSend) Term.onAccent else Term.dim) }
    }
}

/**
 * Has the keyboard leave what is typed in [content] alone. Turning autocorrect off is only a hint, which
 * SwiftKey for one ignores, and calling the field a visible password brings up OnePlus's own keyboard and
 * blacks out the screen. A field without a type gets plain keys from every keyboard, as the terminal does.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TypedAsIs(isOn: Boolean, content: @Composable () -> Unit) {
    val current by rememberUpdatedState(isOn)
    InterceptPlatformTextInput(
        { request, next ->
            next.startInputMethod { info ->
                request.createInputConnection(info).also {
                    if (current) info.inputType = InputType.TYPE_NULL
                }
            }
        },
        content,
    )
}
