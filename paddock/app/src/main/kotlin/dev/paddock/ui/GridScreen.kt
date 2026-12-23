package dev.paddock.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.paddock.rex.PaneId
import dev.paddock.rex.RexHost
import dev.paddock.terminal.Term
import dev.paddock.terminal.styledScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

@Composable
fun GridScreen(
    host: RexHost, current: PaneId, onBack: () -> Unit, onOpen: (PaneId) -> Unit, onNewTab: () -> Unit,
    onClosed: (what: String) -> Unit, run: (suspend () -> Unit) -> Unit,
) {
    val state by host.state.collectAsState()
    val session = state.session(current.session)
    val colors = Term
    val panes = session?.terminals.orEmpty().map { PaneId(current.session, it.id) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(state.loaded, session == null) { if (state.loaded && session == null) onBack() }
    Column(Modifier.fillMaxSize().background(Term.background).statusBarsPadding()) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.Default.Close, "Close", tint = Term.text) }
            Column(Modifier.weight(1f)) {
                Text(session?.label.orEmpty(), color = Term.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("${host.name} · ${panes.size} ${if (panes.size == 1) "pane" else "panes"}", color = Term.dim, fontSize = 13.sp)
            }
            SessionMenu(host, current.session, onClosed, run)
        }
        LazyVerticalGrid(
            GridCells.Adaptive(150.dp), Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(panes, { it.block }) { pane ->
                val shown = state.panes[pane.block]
                val screen by produceState(AnnotatedString(""), pane, colors) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) {
                        try {
                            value = withContext(Dispatchers.Default) { styledScreen(host.screen(pane), colors) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Keep the last picture until the next read works.
                        }
                        delay(2.seconds)
                    } }
                }
                Column(Modifier.clickable { onOpen(pane) }) {
                    BoxWithConstraints(
                        Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(20.dp)).background(Term.deep)
                            .border(2.dp, if (pane == current) Term.accent else Term.key, RoundedCornerShape(20.dp)).padding(9.dp),
                    ) {
                        // A monospaced character is 0.6 of its font size wide.
                        val columns = (screen.text.lineSequence().maxOfOrNull { it.length } ?: 0).coerceIn(40, 100)
                        val size = with(LocalDensity.current) { (maxWidth / (columns * 0.6f)).toSp() }
                        Text(screen, color = Term.text, fontFamily = LocalTerminalFont.current, fontSize = size, lineHeight = size * 1.35f, softWrap = false, overflow = TextOverflow.Clip)
                    }
                    Row(Modifier.padding(top = 7.dp), Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
                        ProgramIcon(shown.program(), 22.dp)
                        Text(state.nameOf(pane), Modifier.weight(1f, fill = false), color = Term.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        StatusBadge(shown?.status)
                    }
                }
            }
        }
        ExtendedFloatingActionButton(onNewTab, Modifier.align(Alignment.End).navigationBarsPadding().padding(16.dp), containerColor = Term.accent, contentColor = Term.onAccent) {
            Icon(Icons.Default.Add, null)
            Text("New tab", Modifier.padding(start = 8.dp))
        }
    }
}
