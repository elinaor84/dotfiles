package dev.paddock.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.paddock.data.USB_ADDRESS
import dev.paddock.rex.RexHost
import dev.paddock.ssh.SshAddress
import dev.paddock.terminal.Term

/** A computer's name: the first part of its address, as Tailscale names devices. */
val RexHost.name: String
    get() = when {
        address == USB_ADDRESS -> "Computer over USB"
        else -> SshAddress.parse(address)?.name ?: address.substringAfter("://").substringBefore('.')
    }

fun Modifier.focusOnShow() = composed {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { requester.requestFocus() }
    focusRequester(requester)
}

@Composable
fun ComputerIcon(color: Color, size: Dp = 22.dp) = Canvas(Modifier.size(size)) {
    val line = this.size.width / 12
    drawRoundRect(color, Offset(line * 1.5f, line * 2), Size(line * 9, line * 6.2f), CornerRadius(line), style = Stroke(line))
    drawLine(color, Offset(line / 2, line * 10), Offset(line * 11.5f, line * 10), line)
}

@Composable
fun GridIcon(color: Color) = Canvas(Modifier.size(20.dp)) {
    val cell = size.width * 0.4f
    for (x in 0..1) for (y in 0..1) {
        drawRoundRect(color, Offset(x * (size.width - cell), y * (size.height - cell)), Size(cell, cell), CornerRadius(cell / 5))
    }
}

@Composable
fun KeyboardIcon(color: Color) = Canvas(Modifier.size(20.dp)) {
    val line = size.width / 12
    drawRoundRect(color, Offset(line / 2, line * 2.5f), Size(line * 11, line * 7), CornerRadius(line * 1.5f), style = Stroke(line))
    for (x in 0..2) drawCircle(color, line * 0.7f, Offset(line * (3 + 3 * x), line * 4.9f))
    drawLine(color, Offset(line * 3.5f, line * 7.4f), Offset(line * 8.5f, line * 7.4f), line)
}

@Composable
fun AskDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text(confirm) } },
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
)

@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, Modifier.focusOnShow(), singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton({ onDismiss(); onConfirm(name.trim()) }) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun RenameSession(host: RexHost, session: String, onDismiss: () -> Unit, run: (suspend () -> Unit) -> Unit) =
    NameDialog("Rename session", host.state.value.session(session)?.label.orEmpty(), "Rename", onDismiss) { name -> run { host.renameSession(session, name) } }

@Composable
fun CloseSession(host: RexHost, session: String, onDismiss: () -> Unit, onClosed: (what: String) -> Unit, run: (suspend () -> Unit) -> Unit) {
    val label = remember { host.state.value.session(session)?.label ?: "this session" }
    AskDialog("Close $label?", "Every program in it stops after a minute, unless you undo it.", "Close session", onDismiss) {
        run {
            host.closeSession(session)
            onClosed(label)
        }
    }
}

private enum class SessionDialog { RENAME, CLOSE }

@Composable
fun SessionMenu(host: RexHost, session: String, onClosed: (what: String) -> Unit, run: (suspend () -> Unit) -> Unit) = Box {
    var isOpen by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<SessionDialog?>(null) }
    IconButton({ isOpen = true }) { Icon(Icons.Default.MoreVert, "More", tint = Term.text) }
    DropdownMenu(isOpen, { isOpen = false }) {
        DropdownMenuItem({ Text("Rename session") }, { isOpen = false; dialog = SessionDialog.RENAME })
        DropdownMenuItem({ Text("Close session") }, { isOpen = false; dialog = SessionDialog.CLOSE })
    }
    when (dialog) {
        SessionDialog.RENAME -> RenameSession(host, session, { dialog = null }, run)
        SessionDialog.CLOSE -> CloseSession(host, session, { dialog = null }, onClosed, run)
        null -> Unit
    }
}

/** Asks for a new session's name and, with several computers connected, which one to start it on. */
@Composable
fun NewSessionDialog(hosts: List<RexHost>, onDismiss: () -> Unit, onCreate: (RexHost, name: String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(hosts.first()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New session") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, Modifier.focusOnShow(), singleLine = true, label = { Text("Name (optional)") })
                if (hosts.size > 1) for (host in hosts) {
                    Row(Modifier.fillMaxWidth().clickable { chosen = host }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(host == chosen, { chosen = host })
                        Text(host.name)
                    }
                }
            }
        },
        confirmButton = { TextButton({ onDismiss(); onCreate(chosen, name.trim()) }) { Text("Create") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
