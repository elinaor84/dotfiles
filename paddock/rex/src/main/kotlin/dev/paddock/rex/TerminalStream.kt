package dev.paddock.rex

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

interface TerminalSink {
    /** Clears the terminal and draws [screen], everything it shows so far. */
    fun reset(screen: ByteArray)
    fun output(bytes: ByteArray)
}

/** A terminal's size in characters, and a character's in pixels. */
data class TerminalSize(val columns: Int, val rows: Int, val cellWidth: Int, val cellHeight: Int)

/** One open terminal: its live output, what is typed into it, and the claim that makes it fit this screen. */
class TerminalStream internal constructor(
    private val http: OkHttpClient,
    private val url: String,
    private val host: RexHost,
    private val pane: PaneId,
) {
    /** Takes what is typed while the stream is open, and only then: keys for a screen no one sees are lost, not saved up. */
    @Volatile
    private var typed: Channel<ByteArray>? = null

    /** The size this device last asked for. */
    @Volatile
    private var size: TerminalSize? = null

    val isOpen: Boolean get() = typed != null

    /** Types into the terminal. Returns false if there is no connection to type through. */
    fun type(bytes: ByteArray): Boolean = typed?.trySend(bytes)?.isSuccess == true

    /** Makes the terminal follow this device's [size]. With [take] false, only if no other device has it. */
    suspend fun claim(size: TerminalSize, take: Boolean) {
        host.own(pane, take)
        resize(size)
    }

    suspend fun resize(size: TerminalSize) {
        this.size = size
        host.connected().callBlock("resize", pane.session, pane.block) {
            put("columns", size.columns)
            put("rows", size.rows)
            if (size.cellWidth > 0 && size.cellHeight > 0) {
                put("cell_width_px", size.cellWidth)
                put("cell_height_px", size.cellHeight)
            }
        }
    }

    /** Follows the terminal until it closes. Fails when the connection drops. */
    suspend fun follow(sink: TerminalSink) = withContext(Dispatchers.Default.limitedParallelism(1)) {
        val connection = host.connected()
        host.attach(pane.session)
        val ticket = connection.call("data.connect") {
            put("session_id", pane.session)
            put("block_id", pane.block)
            put("data_ref_id", "terminal")
            put("subprotocol", DATA_PROTOCOL)
        }.payload.text("ticket")?.replace('-', '+')?.replace('_', '/')?.decodeBase64() ?: throw IOException("no ticket")

        val messages = Channel<ByteArray>(Channel.UNLIMITED)
        val welcome = CompletableDeferred<ULong>()
        val request = Request.Builder().url("$url/api/data").header("Sec-WebSocket-Protocol", DATA_PROTOCOL).build()
        val socket = http.newWebSocket(request, DataListener(ticket, welcome, messages))
        val keys = Channel<ByteArray>(Channel.UNLIMITED)
        val typing = launch { sendTyped(connection, keys) }
        val screen = Screen(this, connection, sink)
        try {
            val parser = StreamParser(within(10.seconds) { welcome.await() }, screen::output, screen::message)
            typed = keys
            for (bytes in messages) parser.feed(bytes)
        } finally {
            typed = null
            typing.cancel()
            screen.stop()
            socket.close(1000, null)
        }
    }

    private suspend fun sendTyped(connection: RexConnection, keys: Channel<ByteArray>) {
        while (true) {
            var bytes = keys.receive()
            while (true) bytes += keys.tryReceive().getOrNull() ?: break
            try {
                // Each write waits for the one before it, because the server may run two at once.
                connection.callBlock("write", pane.session, pane.block) { put("data", bytes.decodeToString()) }
            } catch (_: RexCallException) {
                // The program has exited, and the terminal shows that.
            }
        }
    }

    /**
     * Draws the terminal's screen and then its output. The stream opens with a snapshot only Ghostty can
     * read, which ends at the first size message. From there the screen is read with `format` instead.
     * Everything here runs on [follow]'s one thread.
     */
    private inner class Screen(private val scope: CoroutineScope, private val connection: RexConnection, private val sink: TerminalSink) {
        private var isDrawn = false
        private var drawing: Job? = null
        private var repair: Job? = null

        /** Counts the pieces of output, to tell whether one came while the screen was being read. */
        private var pieces = 0

        /** `format` leaves out the main screen while a full-screen program covers it. */
        private var isMainScreenMissing = false
        private var tail = ""

        /** The terminal had another device's size, so what it printed doesn't fit this one. */
        private var isForeign = false

        fun output(bytes: ByteArray) {
            if (isDrawn) sink.output(bytes)
            pieces++
            if (!isMainScreenMissing) return
            val text = tail + bytes.decodeToString()
            tail = text.takeLast(LEAVE_FULL_SCREEN.length - 1)
            if (LEAVE_FULL_SCREEN in text) draw()
        }

        fun message(message: JsonObject) {
            if (message.text("type") != "resize") return
            val wanted = size
            val isOurs = wanted == null || message.text("cols") == "${wanted.columns}" && message.text("rows") == "${wanted.rows}"
            if (!isDrawn || isOurs && isForeign) draw()
            isForeign = !isOurs
        }

        fun stop() {
            drawing?.cancel()
            repair?.cancel()
        }

        private fun draw() {
            repair?.cancel()
            drawing?.cancel()
            drawing = scope.launch {
                // Output that comes while the screen is read may or may not be in it, so read again.
                repeat(5) {
                    if (showIfCertain()) return@launch
                    delay(60.milliseconds)
                }
                // This program never pauses. Show something now, and put it right when it does.
                show(fullScreen())
                repair = scope.launch { repair() }
            }
        }

        /** Draws again, less and less often, until no output gets in the way. */
        private suspend fun repair() {
            var wait = 1.seconds
            while (wait < 20.seconds) {
                delay(wait)
                wait *= 2
                if (showIfCertain()) return
            }
        }

        private suspend fun showIfCertain(): Boolean {
            val before = pieces
            val text = fullScreen()
            if (pieces != before) return false
            show(text)
            return true
        }

        private fun show(text: String) {
            sink.reset(text.encodeToByteArray())
            isMainScreenMissing = ENTER_FULL_SCREEN in text
            isDrawn = true
        }

        private suspend fun fullScreen(): String {
            val reply = connection.callBlock("format", pane.session, pane.block) {
                put("format", "vt")
                put("max_bytes", PART)
                for (extra in EXTRAS) put("extra_$extra", true)
            }
            val first = RexJson.decodeFromJsonElement(FormatReply.serializer(), reply.payload)
            val id = first.id ?: return first.content
            val text = StringBuilder(first.content)
            while (true) {
                val part = connection.callBlock("blob_read", pane.session, pane.block) {
                    put("id", id)
                    put("offset", text.toString().encodeToByteArray().size)
                    put("max_bytes", PART)
                }
                val blob = RexJson.decodeFromJsonElement(BlobReply.serializer(), part.payload)
                text.append(blob.data)
                if (blob.eof || blob.data.isEmpty()) return text.toString()
            }
        }
    }

    private class DataListener(
        private val ticket: ByteString,
        private val welcome: CompletableDeferred<ULong>,
        private val messages: Channel<ByteArray>,
    ) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send((byteArrayOf(HELLO) + ticket.toByteArray()).toByteString())
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (welcome.isCompleted) {
                messages.trySend(bytes.toByteArray())
            } else if (bytes.size == 32 && bytes[0] == WELCOME) {
                welcome.complete(ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).getLong(24).toULong())
            } else {
                welcome.completeExceptionally(IOException("the terminal refused the connection"))
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            end(if (code == BLOCK_CLOSED || code == 1000) null else IOException(reason))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end(t)

        private fun end(cause: Throwable?) {
            welcome.completeExceptionally(cause ?: IOException("the terminal closed"))
            messages.close(cause)
        }
    }

    private companion object {
        const val DATA_PROTOCOL = "rex.data.terminal.v1"
        const val HELLO: Byte = 0x01
        const val WELCOME: Byte = 0x81.toByte()
        const val BLOCK_CLOSED = 4000
        const val PART = 900_000
        const val ENTER_FULL_SCREEN = "\u001b[?1049h"
        const val LEAVE_FULL_SCREEN = "\u001b[?1049l"
        val EXTRAS = listOf("cursor", "modes", "style", "charsets", "scrolling_region", "keyboard", "kitty_keyboard", "hyperlink", "tabstops")
    }
}
