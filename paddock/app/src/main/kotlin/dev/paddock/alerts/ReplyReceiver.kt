package dev.paddock.alerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import dev.paddock.PaddockApp
import dev.paddock.rex.Link
import dev.paddock.rex.ProgramState
import dev.paddock.rex.RexCallException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/** Types a notification's reply into its pane. */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as PaddockApp
        val address = PaneAddress.from(intent) ?: return
        val line = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Alerts.REPLY)?.toString()?.trim().orEmpty()
        val pending = goAsync()
        app.scope.launch {
            try {
                app.alerts.answered(address, line, app.send(address, line))
                app.pauseIfAway()
            } finally {
                pending.finish()
            }
        }
    }
}

/** How sending a reply went. [problem] is what to tell the person, or null if it was sent. */
enum class Sending(val problem: String?) {
    SENT(null),
    LOCKED("Open the app to reply."),
    EMPTY("It was empty."),
    REMOVED("That computer was removed."),
    MOVED_ON("The program has moved on. Open it to see where it is."),
    NOT_REACHED("The computer can't be reached."),
    UNSURE("It may not have arrived. Open it to check."),
}

private suspend fun PaddockApp.send(address: PaneAddress, line: String): Sending {
    if (!lock.allowsReplies) return Sending.LOCKED
    if (line.isEmpty()) return Sending.EMPTY
    val host = hosts.value.firstOrNull { it.address == address.host } ?: return Sending.REMOVED
    // Android may have stopped the app since, and started it again just for this reply.
    connect()
    val state = withTimeoutOrNull(6.seconds) { host.state.first { it.link == Link.Up } } ?: return Sending.NOT_REACHED
    val pane = state.panes[address.pane.block]
    // Anything but a finished program would take the line for something else, a shell for a command.
    if (pane?.status?.state != ProgramState.DONE) return Sending.MOVED_ON
    // From here on the line may have been typed whatever the answer, so it is never offered again.
    return try {
        withTimeoutOrNull(3.seconds) {
            host.sendLine(address.pane, line.replace('\n', ' '))
            Sending.SENT
        } ?: Sending.UNSURE
    } catch (_: IOException) {
        Sending.UNSURE
    } catch (_: RexCallException) {
        Sending.MOVED_ON
    }
}
