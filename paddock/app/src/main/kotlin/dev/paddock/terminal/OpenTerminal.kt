package dev.paddock.terminal

import android.content.Context
import dev.paddock.rex.Link
import dev.paddock.rex.PaneId
import dev.paddock.rex.RexHost
import dev.paddock.rex.TerminalSink
import dev.paddock.rex.TerminalSize
import io.github.xchacha20_poly1305.libghostty.GhosttyAndroidClipboard
import io.github.xchacha20_poly1305.libghostty.GhosttyTerminalSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

/** A Rex terminal shown on this device: feeds its output to Ghostty and what is typed back to Rex. */
class OpenTerminal(context: Context, private val host: RexHost, private val pane: PaneId) {
    enum class Phase { Opening, Live, Reconnecting, Closed }

    private val stream = host.terminal(pane)
    private val size = MutableStateFlow<TerminalSize?>(null)
    private val isShown = MutableStateFlow(false)
    private val _phase = MutableStateFlow(Phase.Opening)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** True while output is being fed. Ghostty answers programs' queries then, but Rex's own terminal already has. */
    private val feeding = ThreadLocal.withInitial { false }

    val session = GhosttyTerminalSession().apply {
        clipboard = GhosttyAndroidClipboard(context)
        transport = object : GhosttyTerminalSession.Transport {
            override fun sendInput(data: ByteArray) {
                if (feeding.get() != true) stream.type(data)
            }

            override fun sendResize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {
                if (columns > 0 && rows > 0) size.value = TerminalSize(columns, rows, widthPixels / columns, heightPixels / rows)
            }

            override fun close() = Unit
        }
    }

    private val sink = object : TerminalSink {
        override fun reset(screen: ByteArray) {
            feed("\u001bc".encodeToByteArray() + screen)
            _phase.value = Phase.Live
        }

        override fun output(bytes: ByteArray) = feed(bytes)
    }

    private fun feed(bytes: ByteArray) {
        feeding.set(true)
        try {
            session.feedOutput(bytes)
        } finally {
            feeding.set(false)
        }
    }

    /** Follows the terminal while it is on screen. Off screen, the computer has it back. Runs until cancelled. */
    suspend fun run(): Nothing = withContext(Dispatchers.Default) {
        isShown.collectLatest { isShown ->
            if (!isShown) return@collectLatest
            try {
                followUntilClosed()
                _phase.value = Phase.Closed
            } finally {
                if (phase.value == Phase.Live) _phase.value = Phase.Reconnecting
                withContext(NonCancellable) { host.release(pane) }
            }
        }
    }

    private suspend fun followUntilClosed() {
        // Opening it takes it from another device. A reconnect alone must not take it from someone at the computer.
        var take = true
        while (true) {
            host.state.first { it.link == Link.Up }
            try {
                return coroutineScope {
                    var told = size.filterNotNull().first()
                    stream.claim(told, take)
                    take = false
                    val resizing = launch {
                        size.filterNotNull().collect {
                            if (it != told) stream.resize(it)
                            told = it
                        }
                    }
                    stream.follow(sink)
                    resizing.cancel()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (host.state.value.link == Link.Up && pane !in host.state.value) return
                if (phase.value == Phase.Live) _phase.value = Phase.Reconnecting
                delay(500.milliseconds)
            }
        }
    }

    /** The terminal came on screen or left it. */
    fun show(isShown: Boolean) {
        this.isShown.value = isShown
    }

    /** Fits the terminal to this screen, taking it from whatever device has it. */
    suspend fun take() = stream.claim(size.filterNotNull().first(), take = true)

    /**
     * Sends a whole message, then Enter once the program has taken it in. Only several lines are a paste.
     * Returns false, with nothing sent, if there is no connection.
     */
    suspend fun send(message: String): Boolean {
        if (!stream.isOpen) return false
        if ('\n' in message) {
            session.paste(message, GhosttyTerminalSession.PasteProtection.DISABLED)
        } else {
            session.sendTypedInput(message.encodeToByteArray())
        }
        delay(RexHost.ENTER_DELAY)
        session.sendTypedInput("\r".encodeToByteArray())
        return true
    }

    /** Call it once [run] has ended. */
    suspend fun close() = withContext(Dispatchers.Main) { session.close() }
}
