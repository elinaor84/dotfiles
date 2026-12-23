package dev.paddock.rex

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The address answered, but not as a Rex server that lets this device in. */
class RefusedException(val status: Int) : IOException("the server answered $status")

/** How this app appears to the server and in `rex client ls`. */
data class ClientInfo(val version: String, val label: String)

/** One control connection: method calls and events. It ends once; [RexHost] opens the next one. */
class RexConnection private constructor(private val client: ClientInfo, private val reconnectToken: String?) {
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Reply>>()
    private val nextId = AtomicLong()
    private val welcome = CompletableDeferred<WelcomeClient>()
    private val _events = Channel<Event>(Channel.UNLIMITED)
    private lateinit var socket: WebSocket

    /** Closes when the connection ends, with the cause if it failed. */
    val events: ReceiveChannel<Event> get() = _events
    lateinit var clientId: String
        private set
    lateinit var nextReconnectToken: String
        private set

    suspend fun call(method: String, arguments: JsonObjectBuilder.() -> Unit = {}): Reply {
        val id = nextId.incrementAndGet().toString()
        val reply = CompletableDeferred<Reply>()
        waiting[id] = reply
        try {
            val request = buildJsonObject {
                put("type", "request")
                put("id", id)
                put("method", method)
                putJsonObject("payload", arguments)
            }
            if (_events.isClosedForSend || !socket.send(request.toString())) throw IOException("not connected")
            return within(20.seconds) { reply.await() }
        } finally {
            waiting.remove(id)
        }
    }

    suspend fun callBlock(
        method: String,
        sessionId: String,
        blockId: String,
        arguments: JsonObjectBuilder.() -> Unit = {},
    ): Reply = call("$TERMINAL.$method") {
        put("session_id", sessionId)
        put("block_id", blockId)
        putJsonObject("args", arguments)
    }

    /** Drops the connection without a goodbye, so the server keeps the client for a minute. */
    fun drop() = socket.cancel()

    private fun end(cause: Throwable?) {
        val error = cause ?: IOException("connection closed")
        welcome.completeExceptionally(error)
        _events.close(error)
        waiting.values.forEach { it.completeExceptionally(error) }
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val hello = buildJsonObject {
                put("type", "hello")
                put("api_revision", API_REVISION)
                reconnectToken?.let { put("reconnect_token", it) }
                putJsonObject("client") {
                    put("kind", "app")
                    put("platform", "other")
                    put("name", "Paddock")
                    put("version", client.version)
                    put("label", client.label)
                }
            }
            webSocket.send(hello.toString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = RexJson.decodeFromString<Incoming>(text)
            when (message.type) {
                "welcome" -> message.client?.let(welcome::complete)
                    ?: welcome.completeExceptionally(IOException("this Rex server is too old"))

                "response" -> {
                    val reply = waiting[message.id] ?: return
                    val error = message.error
                    if (error != null) {
                        reply.completeExceptionally(RexCallException(error))
                    } else {
                        reply.complete(Reply(message.seq, message.payload as? JsonObject ?: JsonObject(emptyMap())))
                    }
                }

                "event" -> message.payload?.let { _events.trySend(unwrap(message.seq, it.jsonObject)) }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            end(IOException(reason.ifEmpty { "closed by the server ($code)" }))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end(null)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            end(if (response != null) RefusedException(response.code) else t)
    }

    companion object {
        suspend fun open(http: OkHttpClient, url: String, info: ClientInfo, reconnectToken: String?, timeout: Duration = 10.seconds): RexConnection {
            val connection = RexConnection(info, reconnectToken)
            val request = Request.Builder().url("$url/api/control").header("Sec-WebSocket-Protocol", "rex.control.v1").build()
            connection.socket = http.newWebSocket(request, connection.Listener())
            try {
                val client = within(timeout) { connection.welcome.await() }
                connection.clientId = client.id
                connection.nextReconnectToken = client.reconnectToken
            } catch (e: Throwable) {
                connection.drop()
                throw e
            }
            return connection
        }

        internal fun unwrap(seq: Long, event: JsonObject, sessionId: String? = null): Event {
            val type = event.text("type").orEmpty()
            val payload = event["payload"] as? JsonObject ?: JsonObject(emptyMap())
            return when (type) {
                "session_event" -> unwrap(seq, payload["event"] as JsonObject, payload.text("session_id"))
                "block_event" -> Event(
                    seq, payload.text("name").orEmpty(), sessionId, payload.text("block_id"),
                    payload["payload"] as? JsonObject ?: JsonObject(emptyMap()),
                )
                else -> Event(seq, type, sessionId ?: payload.text("session_id"), payload.text("block_id"), payload)
            }
        }
    }
}

/**
 * Waits for [result] and fails with an [IOException] when it takes too long. `withTimeout` throws a
 * cancellation instead, which would end the coroutine that is meant to try again.
 */
internal suspend fun <T : Any> within(limit: Duration, result: suspend () -> T): T =
    withTimeoutOrNull(limit) { result() } ?: throw IOException("the computer didn't answer in time")

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.jsonPrimitive?.contentOrNull
