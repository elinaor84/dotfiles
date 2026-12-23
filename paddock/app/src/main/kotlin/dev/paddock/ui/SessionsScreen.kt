package dev.paddock.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.paddock.data.USB_ADDRESS
import dev.paddock.rex.HostState
import dev.paddock.rex.Link
import dev.paddock.rex.Pane
import dev.paddock.rex.PaneId
import dev.paddock.rex.ProgramState
import dev.paddock.rex.RefusedException
import dev.paddock.rex.RexHost
import dev.paddock.security.mayUseNetwork
import dev.paddock.ssh.KeyLostException
import dev.paddock.ssh.NotFoundException
import dev.paddock.ssh.NotPairedException
import dev.paddock.ssh.SshAddress
import dev.paddock.ssh.SshException
import dev.paddock.ssh.WrongComputerException
import kotlinx.coroutines.delay
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

@Composable
fun SessionsScreen(
    hosts: List<RexHost>,
    onOpen: (RexHost, PaneId, reply: Boolean) -> Unit,
    /** Is given the computers to choose from. */
    onNewSession: (List<RexHost>) -> Unit,
    onNewTab: (RexHost, String) -> Unit,
    onAddHost: () -> Unit,
    onSettings: () -> Unit,
) {
    val all = hosts.map { it to it.state.collectAsStateWithLifecycle().value }
    var query by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(Filter()) }
    var folded by remember { mutableStateOf(emptySet<Pair<String, String>>()) }
    val states = all.filter { (host) -> filter.host == null || filter.host == host.address }
    val now by produceState(Instant.now()) { while (true) { delay(20.seconds); value = Instant.now() } }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().imePadding()) {
        Text("Sessions", Modifier.padding(start = 20.dp, top = 10.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        if (hosts.isEmpty()) {
            NoHosts(Modifier.weight(1f), onAddHost)
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                for ((host, state) in states) {
                    for (session in state.sessions) for (block in session.terminals) {
                        val pane = PaneId(session.id, block.id)
                        if (state.panes[block.id]?.status?.state == ProgramState.BLOCKED && query == null) {
                            item("need/${host.address}/${block.id}") { NeedsYou(state, pane, now, { onOpen(host, pane, false) }, { onOpen(host, pane, true) }) }
                        }
                    }
                }
                var shown = 0
                for ((host, state) in states) {
                    item("host/${host.address}") { HostRow(host, state) }
                    for (session in state.sessions) {
                        val rows = session.terminals.map { PaneId(session.id, it.id) }.filter { state.matches(query, it) && filter.lets(state.panes[it.block]) }
                        if (rows.isEmpty() && (filter.needsAttention || !query.isNullOrBlank())) continue
                        shown += rows.size
                        // One computer can be added twice, over USB and Tailscale, with the same sessions.
                        val key = host.address to session.id
                        val isFolded = key in folded
                        item("session/$key") {
                            SessionHeader(session.label, isFolded, { onNewTab(host, session.id) }) {
                                folded = if (isFolded) folded - key else folded + key
                            }
                        }
                        if (!isFolded && rows.isNotEmpty()) item("rows/$key") {
                            Column(Modifier.padding(horizontal = 14.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
                                rows.forEachIndexed { index, pane ->
                                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    PaneRow(state, pane, now, Modifier.clickable { onOpen(host, pane, false) }.padding(horizontal = 15.dp, vertical = 11.dp))
                                }
                            }
                        }
                    }
                }
                if (shown == 0 && (filter.needsAttention || !query.isNullOrBlank())) item("nothing") {
                    Text(
                        if (query.isNullOrBlank()) "Nothing is blocked, failed or done." else "Nothing matches.",
                        Modifier.fillMaxWidth().padding(40.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            BottomBar(query, { query = it }, filter, hosts, { filter = it }, onSettings) { onNewSession(states.filter { (_, state) -> state.link == Link.Up }.map { it.first }) }
        }
    }
}

/** Android may take the permission back from an app that isn't used. */
const val NO_NETWORK = "Paddock isn't allowed to use your network. Allow it in the system's settings, under Apps > Paddock > Permissions."

private fun Link.Down.explain(host: RexHost): String {
    val causes = generateSequence<Throwable>(cause) { it.cause }.take(5)
    val status = causes.filterIsInstance<RefusedException>().firstOrNull()?.status
    val problem = causes.filterIsInstance<SshException>().firstOrNull()
    return when {
        problem != null -> problem.explain()
        host.address == USB_ADDRESS -> "Not connected. Run scripts/link.sh on the computer."
        SshAddress.parse(host.address) != null -> "The computer answers, but Rex isn't running on it."
        status == 403 -> "This computer doesn't let your Tailscale account in."
        status != null -> "That address isn't a Rex server (it answered $status)."
        else -> "Can't reach it. Check that Tailscale is on, on both devices."
    }
}

fun SshException.explain(): String = when (this) {
    is NotFoundException -> "Can't find it. It has to be awake, and on the same Wi-Fi as this device."
    is NotPairedException -> "It doesn't know this device. Pair again with scripts/pair.sh."
    is KeyLostException -> "This device lost its key. Pair again with scripts/pair.sh."
    is WrongComputerException -> "Another computer answered at its address. Pair again with scripts/pair.sh."
}

private fun HostState.matches(query: String?, pane: PaneId): Boolean {
    if (query.isNullOrBlank()) return true
    val shown = panes[pane.block]
    return listOf(nameOf(pane), shown.program().name, shown.folder(), shown.summary(), session(pane.session)?.label.orEmpty()).any { it.contains(query.trim(), ignoreCase = true) }
}

private data class Filter(val host: String? = null, val needsAttention: Boolean = false) {
    fun lets(pane: Pane?) = !needsAttention || pane?.status?.state?.needsAttention == true
}

@Composable
private fun HostRow(host: RexHost, state: HostState) {
    Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ComputerIcon(MaterialTheme.colorScheme.onBackground)
            Text(host.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        }
        val note = when (val link = state.link) {
            Link.Up -> if (state.sessions.isEmpty()) "No sessions yet" else null
            Link.Connecting -> "Connecting…"
            is Link.Down -> if (SshAddress.parse(host.address) != null && !LocalContext.current.mayUseNetwork) NO_NETWORK else link.explain(host)
        }
        if (note != null) Text(note, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SessionHeader(label: String, isFolded: Boolean, onNewTab: () -> Unit, onFold: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        IconButton(onNewTab) { Icon(Icons.Default.Add, "New tab in $label", Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant) }
        IconButton(onFold) {
            Icon(if (isFolded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, if (isFolded) "Expand" else "Collapse", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PaneRow(state: HostState, id: PaneId, now: Instant, modifier: Modifier = Modifier) {
    val pane = state.panes[id.block]
    val program = pane.program()
    val status = pane?.status
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        ProgramIcon(program)
        Column(Modifier.weight(1f)) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(state.nameOf(id)) }
                    withStyle(SpanStyle(MaterialTheme.colorScheme.onSurfaceVariant, 13.sp)) { append("  " + pane.folder()) }
                },
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface,
            )
            val summary = pane.summary()
            if (summary.isNotEmpty()) {
                Text(summary, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (status != null) Column(horizontalAlignment = Alignment.End) {
            StatusBadge(status)
            Text(status.age(now), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NeedsYou(state: HostState, pane: PaneId, now: Instant, onOpen: () -> Unit, onReply: () -> Unit) {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.tertiaryContainer).padding(15.dp)) {
        PaneRow(state, pane, now)
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onOpen) { Text("Open") }
            FilledTonalButton(onReply) { Text("Reply") }
        }
    }
}

@Composable
private fun BottomBar(
    query: String?, onQuery: (String?) -> Unit, filter: Filter, hosts: List<RexHost>, onFilter: (Filter) -> Unit,
    onSettings: () -> Unit, onNewSession: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (query == null) {
            SquareButton(Icons.Default.Settings, "Settings", onClick = onSettings)
            SquareButton(Icons.Default.Search, "Search") { onQuery("") }
            FilterButton(filter, hosts, onFilter)
            Spacer(Modifier.weight(1f))
            ExtendedFloatingActionButton(
                onNewSession, containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.width(8.dp))
                Text("New session")
            }
        } else {
            OutlinedTextField(query, onQuery, Modifier.weight(1f).focusOnShow(), placeholder = { Text("Search sessions") }, singleLine = true, shape = RoundedCornerShape(16.dp))
            SquareButton(Icons.Default.Close, "Close search") { onQuery(null) }
        }
    }
}

@Composable
private fun SquareButton(icon: ImageVector, label: String, isOn: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(if (isOn) colors.primary else colors.surfaceContainerHigh).clickable(onClick = onClick), Alignment.Center) {
        Icon(icon, label, tint = if (isOn) colors.onPrimary else colors.onSurface)
    }
}

@Composable
private fun FilterButton(filter: Filter, hosts: List<RexHost>, onFilter: (Filter) -> Unit) = Box {
    var isOpen by remember { mutableStateOf(false) }
    SquareButton(Icons.Default.Menu, "Filter", isOn = filter != Filter()) { isOpen = true }
    DropdownMenu(isOpen, { isOpen = false }) {
        @Composable fun item(label: String, isChosen: Boolean, next: Filter) = DropdownMenuItem(
            { Text(label) }, { isOpen = false; onFilter(next) },
            trailingIcon = { if (isChosen) Icon(Icons.Default.Check, "Chosen") },
        )
        item("Blocked, failed or done", filter.needsAttention, filter.copy(needsAttention = !filter.needsAttention))
        if (hosts.size > 1) {
            HorizontalDivider()
            item("All computers", filter.host == null, filter.copy(host = null))
            for (host in hosts) item(host.name, filter.host == host.address, filter.copy(host = host.address))
        }
    }
}

@Composable
private fun NoHosts(modifier: Modifier, onAddHost: () -> Unit) {
    Column(modifier.fillMaxWidth().padding(40.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        ComputerIcon(MaterialTheme.colorScheme.onSurfaceVariant, 56.dp)
        Spacer(Modifier.height(20.dp))
        Text("No computers yet", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(10.dp))
        Text("Add the computer that runs Rex to see its sessions here.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Button(onAddHost) { Text("Add a computer") }
    }
}
