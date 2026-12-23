package dev.paddock.rex

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Plays a Rex server with messages recorded from one at API revision 41. */
class RexHostTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private lateinit var host: RexHost

    @Before
    fun start() {
        server.start()
        host = RexHost(server.url("/").toString().removeSuffix("/"), ClientInfo("test", "test"), OkHttpClient(), scope, openTimeout = 300.milliseconds)
    }

    @After
    fun stop() {
        host.stop()
        scope.cancel()
        server.close()
    }

    private fun accept(play: Server) = server.enqueue(MockResponse.Builder().webSocketUpgrade(play).build())

    private fun await(condition: (HostState) -> Boolean): HostState = runBlocking { withTimeout(8.seconds) { host.state.first(condition) } }

    @Test
    fun `lists sessions with what runs in them`() {
        accept(Server())
        host.start()
        val state = await { it.link == Link.Up }
        assertEquals(listOf("work"), state.sessions.map { it.label })
        val pane = state.panes.getValue(BLOCK)
        assertEquals("claude", pane.process?.command)
        assertEquals(ProgramState.WORKING, pane.status?.state)
        assertEquals("client:me", state.clientId)
    }

    @Test
    fun `tries again after a server that never answers`() {
        accept(Server(isSilent = true))
        accept(Server())
        host.start()
        await { it.link is Link.Down }
        await { it.link == Link.Up }
    }

    @Test
    fun `keeps a status event that overtakes the read of the others`() {
        val play = Server(beforeStatus = { server ->
            server.event("program_status_changed", """{"id":"build","record":{"id":"build","state":"blocked","kind":"permission","updated_at":"2026-12-16T12:00:02Z"},"reason":"report"}""")
        })
        accept(play)
        host.start()
        val state = await { it.link == Link.Up && it.panes[BLOCK]?.statuses?.size == 2 }
        assertEquals(ProgramState.BLOCKED, state.panes.getValue(BLOCK).status?.state)
        assertEquals(Wait.PERMISSION, state.panes.getValue(BLOCK).status?.kind)
    }

    @Test
    fun `forgets the panes of a destroyed session and reads them again when it comes back`() {
        val play = Server()
        accept(play)
        host.start()
        await { it.link == Link.Up }
        play.send("""{"type":"event","seq":${play.nextSeq()},"payload":{"type":"session_destroyed","payload":{"session_id":"$SESSION"}}}""")
        assertTrue(await { it.sessions.isEmpty() }.panes.isEmpty())
        play.send("""{"type":"event","seq":${play.nextSeq()},"payload":{"type":"session_created","payload":{"session":{"session_id":"$SESSION","label":"work"}}}}""")
        await { it.panes[BLOCK]?.process?.command == "claude" }
    }

    @Test
    fun `takes a state it doesn't know for idle`() {
        val status = RexJson.decodeFromString(ProgramStatus.serializer(), """{"state":"pondering","kind":"tea","updated_at":"2026-12-16T12:00:00Z"}""")
        assertEquals(ProgramState.IDLE, status.state)
        assertEquals(null, status.kind)
    }

    private class Server(private val isSilent: Boolean = false, private val beforeStatus: (Server) -> Unit = {}) : WebSocketListener() {
        private lateinit var socket: WebSocket
        private val calls = CopyOnWriteArrayList<String>()
        private var seq = 0

        fun nextSeq() = ++seq

        fun send(text: String) = socket.send(text)

        fun event(name: String, payload: String) = send(
            """{"type":"event","seq":${nextSeq()},"payload":{"type":"session_event","payload":{"session_id":"$SESSION","event":{"type":"block_event","payload":{"block_id":"$BLOCK","creator_name":"$TERMINAL","name":"$name","payload":$payload}}}}}""",
        )

        override fun onMessage(webSocket: WebSocket, text: String) {
            socket = webSocket
            if (isSilent) return
            val message = RexJson.parseToJsonElement(text).jsonObject
            if (message.text("type") == "hello") {
                send("""{"type":"welcome","protocol":"rex.control.v1","limits":{"max_message_bytes":1048576},"client":{"id":"client:me","reconnect_token":"t","resumed":false},"api_revision":41}""")
                return
            }
            val method = message.getValue("method").jsonPrimitive.content
            val isFirst = method !in calls
            calls += method
            if (method == "$TERMINAL.program_status" && isFirst) beforeStatus(this)
            // The first read was on its way before the event, so only a second one has both records.
            val records = listOfNotNull(
                """{"state":"working","effective_app":"claude-code","msg":"Thinking","updated_at":"2026-12-16T12:00:00Z"}""",
                """{"id":"build","state":"blocked","kind":"permission","updated_at":"2026-12-16T12:00:02Z"}""".takeIf { !isFirst },
            ).joinToString(",")
            val reply = when (method) {
                "session.bootstrap" -> """{"client_id":"client:me","attach_all":{"sessions":[{"session_id":"$SESSION","label":"work"}]}}"""
                "session.view" -> """{"revision":2000000023,"session_id":"$SESSION","label":"work","active_window_id":"window:1","windows":[{"window_id":"window:1","label":"Window 3bc0e834","focused_block_id":"$BLOCK","layers":[{"layer_id":"layer:1","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"$BLOCK"},"blocks":[{"block_id":"$BLOCK","label":"shell","creator_name":"$TERMINAL","flavor":"$TERMINAL.shell","owner":"client:mac"},{"block_id":"block:bar","label":"sidebar","creator_name":"$TERMINAL","flavor":"$TERMINAL.shell"}]}]}]}"""
                "$TERMINAL.title" -> """{"title":"~/code"}"""
                "$TERMINAL.process" -> """{"last_exit":null,"foreground":{"pid":767,"user_id":503,"user":"me","name":"node","path":"/opt/node","argv0":"claude","cwd":"/Users/me/code"},"home":"/Users/me"}"""
                "$TERMINAL.program_status" -> """{"records":[$records]}"""
                else -> "{}"
            }
            send("""{"type":"response","id":"${message.text("id")}","seq":$seq,"payload":$reply}""")
        }
    }

    private companion object {
        const val SESSION = "session:1"
        const val BLOCK = "block:1"
    }
}
