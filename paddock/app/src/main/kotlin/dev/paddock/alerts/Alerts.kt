package dev.paddock.alerts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import dev.paddock.MainActivity
import dev.paddock.R
import dev.paddock.data.Settings
import dev.paddock.rex.HostState
import dev.paddock.rex.Pane
import dev.paddock.rex.PaneId
import dev.paddock.rex.ProgramState
import dev.paddock.rex.RexHost
import dev.paddock.rex.Wait
import dev.paddock.security.AppLock
import dev.paddock.ui.folder
import dev.paddock.ui.program
import dev.paddock.ui.summary
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Tells the person when a program on a computer needs them or is done. */
class Alerts(private val context: Context, private val settings: Settings, private val lock: AppLock) {
    private val manager = NotificationManagerCompat.from(context)

    /** The pane on screen. Its news needs no notification. */
    @Volatile
    var visible: PaneId? = null
        set(value) {
            field = value
            value?.let { cancel(it.block) }
        }

    init {
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(NEEDS_YOU, "Needs you", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(FINISHED, "Finished or failed", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(WATCHING, "Connected in the background", NotificationManager.IMPORTANCE_MIN),
            ),
        )
    }

    /** Whether the person lets the app notify, which since Android 13 they are asked. */
    val isAllowed: Boolean get() = manager.areNotificationsEnabled()

    val isWanted: Boolean get() = isAllowed && (settings.alertNeedsYou || settings.alertFinished)

    /** Follows [host] until cancelled. What it shows at first is old news. */
    suspend fun watch(host: RexHost): Nothing = coroutineScope {
        launch { notices(host) }
        var before: HostState? = null
        host.state.collect { now ->
            if (!now.loaded) return@collect
            before?.let { compare(host, it, now) }
            before = now
        }
    }

    /** Takes back everything said about a computer that was removed. */
    fun forget(host: RexHost) = host.state.value.panes.keys.forEach(::cancel)

    private fun compare(host: RexHost, before: HostState, now: HostState) {
        if (before.panes === now.panes) return
        val sessions = now.sessions.flatMap { session -> session.terminals.map { it.id to session.id } }.toMap()
        for ((block, pane) in now.panes) {
            val old = before.panes[block]?.status
            val new = pane.status
            if (old == new) continue
            // A program can report the same state twice. Only a new question is news.
            if (old?.state == new?.state && (new?.state != ProgramState.BLOCKED || old?.copy(updatedAt = null) == new.copy(updatedAt = null))) continue
            val address = PaneAddress(host.address, PaneId(sessions[block] ?: continue, block))
            when (new?.state) {
                ProgramState.BLOCKED -> if (settings.alertNeedsYou) show(address, NEEDS_YOU, pane) else cancel(block)
                ProgramState.DONE, ProgramState.FAILED -> if (settings.alertFinished) show(address, FINISHED, pane) else cancel(block)
                else -> cancel(block)
            }
        }
        for (block in before.panes.keys - now.panes.keys) cancel(block)
    }

    private suspend fun notices(host: RexHost): Nothing = host.notices.collect { notice ->
        val pane = host.state.value.panes[notice.pane.block]
        // A program that reports its status has said the same thing that way.
        if (!settings.alertFinished || pane?.statuses?.isNotEmpty() == true) return@collect
        post(PaneAddress(host.address, notice.pane), FINISHED, notice.title.ifEmpty { pane.program().name }, notice.text, canReply = false)
    }

    private fun show(address: PaneAddress, channel: String, pane: Pane) {
        val name = pane.program().name
        val title = when (pane.status?.state) {
            ProgramState.BLOCKED -> when (pane.status?.kind) {
                Wait.PERMISSION -> "$name asks for permission"
                Wait.QUESTION -> "$name has a question"
                Wait.PASSWORD -> "$name needs a password"
                null -> "$name needs you"
            }
            ProgramState.FAILED -> "$name failed"
            else -> "$name is done"
        }
        // A blocked program is often at a menu, where a typed line and Enter would pick an answer unseen.
        post(address, channel, title, listOf(pane.summary(), pane.folder()).filter { it.isNotEmpty() }.joinToString(" · "), canReply = pane.status?.state == ProgramState.DONE)
    }

    private fun post(address: PaneAddress, channel: String, title: String, text: String, canReply: Boolean) {
        if (address.pane == visible) return
        val hidden = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_notification).setContentTitle("News from your computer").build()
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open(address, reply = false))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(hidden)
        if (canReply) builder.addAction(reply(address))
        notify(address.pane.block, builder.build())
    }

    private fun open(address: PaneAddress, reply: Boolean): PendingIntent = PendingIntent.getActivity(
        context, if (reply) 1 else 0,
        address.into(Intent(context, MainActivity::class.java)).putExtra(REPLY, reply).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * Answers in the notification itself only where no lock is passed by: with the app lock on, or before
     * Android 12 could ask for the screen lock, the button opens the pane instead.
     */
    private fun reply(address: PaneAddress): NotificationCompat.Action {
        if (!lock.allowsReplies || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return NotificationCompat.Action(0, "Reply", open(address, reply = true))
        val send = PendingIntent.getBroadcast(
            context, 0, address.into(Intent(context, ReplyReceiver::class.java)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return NotificationCompat.Action.Builder(0, "Reply", send)
            .addRemoteInput(RemoteInput.Builder(REPLY).setLabel("Next message").build())
            .setAuthenticationRequired(true)
            .build()
    }

    /**
     * Says what became of a reply. Android ignores a cancel right after one, so the notification is
     * replaced by one that goes away on its own.
     */
    fun answered(address: PaneAddress, line: String, sending: Sending) {
        if (sending.problem != null) return post(address, FINISHED, "Reply not sent", sending.problem, canReply = sending == Sending.NOT_REACHED)
        val sent = NotificationCompat.Builder(context, FINISHED).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Reply sent").setContentText(line).setSilent(true).setTimeoutAfter(3_000)
        notify(address.pane.block, sent.build())
    }

    fun watching(computers: Int): Notification = NotificationCompat.Builder(context, WATCHING)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(if (computers == 1) "Watching your computer" else "Watching $computers computers")
        .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setOngoing(true)
        .build()

    // A block's ID is unique and never used again, so it names its notification.
    private fun cancel(block: String) = manager.cancel(block, 0)

    @Suppress("MissingPermission")
    private fun notify(block: String, notification: Notification) {
        if (isAllowed) manager.notify(block, 0, notification)
    }

    companion object {
        const val REPLY = "reply"
        const val WATCHING_ID = 1
        private const val NEEDS_YOU = "needs_you"
        private const val FINISHED = "finished"
        private const val WATCHING = "watching"
    }
}
