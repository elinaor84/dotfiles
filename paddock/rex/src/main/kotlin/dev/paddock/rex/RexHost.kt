package dev.paddock.rex

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

data class Pane(
    val title: String = "",
    val process: ProcessInfo? = null,
    val home: String? = null,
    val statuses: Map<String, ProgramStatus> = emptyMap(),
) {
    /** The report to show: the most pressing one, then the newest. */
    val status: ProgramStatus?
        get() = statuses.values.filter { it.state != ProgramState.IDLE }.maxWithOrNull(compareBy({ it.state }, { it.updatedAt.orEmpty() }))
}

data class HostState(
    val link: Link = Link.Connecting,
    /** True once the sessions of this connection, or an earlier one, have been read. */
    val loaded: Boolean = false,
    /** This device's ID on the server, which a pane's owner is compared with. */
    val clientId: String? = null,
    val sessions: List<SessionView> = emptyList(),
    val panes: Map<String, Pane> = emptyMap(),
) {
    fun session(id: String): SessionView? = sessions.firstOrNull { it.id == id }

    operator fun contains(pane: PaneId): Boolean = session(pane.session)?.windowOf(pane.block) != null
}

/** A desktop notification a program asked for. */
data class Notice(val pane: PaneId, val title: String, val text: String)

sealed interface Link {
    data object Connecting : Link
    data object Up : Link

    data class Down(val cause: Exception) : Link
}

/**
 * A Rex server and everything it shows, kept current from its events. All state is written on one
 * thread at a time, so a change is always applied on top of the one before it.
 */
class RexHost(
    val address: String,
    private val info: ClientInfo,
    private val http: OkHttpClient,
    parent: CoroutineScope,
    /** Where [http] connects to, if that isn't the address itself. */
    private val url: String = address,
    private val openTimeout: Duration = 10.seconds,
) {
    private val writer = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(parent.coroutineContext + writer)
    private val _state = MutableStateFlow(HostState())
    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 16)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var reconnectToken: String? = null

    /** Counts the events seen for each fact of a pane, so a read that began before one is known to be out of date. */
    private val stamps = HashMap<String, Int>()

    /** The panes read on this connection. Events were missed before it, so each one is read again. */
    private val readPanes = HashSet<String>()

    /** Panes left while there was no connection. The server still counts them as this device's. */
    private val unreleased: MutableSet<PaneId> = ConcurrentHashMap.newKeySet()

    /** Claims and releases go one at a time, so that the last one wins. */
    private val ownership = Mutex()

    /** The longest to wait before trying again. */
    @Volatile
    var longestWait: Duration = 1.minutes

    val state: StateFlow<HostState> = _state.asStateFlow()
    val notices: SharedFlow<Notice> = _notices

    @Volatile
    internal var connection: RexConnection? = null
        private set

    /** Follows the server, or tries again at once if it is waiting to. */
    @Synchronized
    fun start() {
        if (loop?.isActive == true) {
            wake.trySend(Unit)
            return
        }
        loop = scope.launch {
            var failures = 0
            while (true) {
                _state.update { if (it.link is Link.Down && failures > 1) it else it.copy(link = Link.Connecting) }
                try {
                    runConnection { failures = 0 }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(link = Link.Down(e)) }
                }
                failures++
                withTimeoutOrNull((1 shl failures.coerceAtMost(10)).seconds.coerceAtMost(longestWait)) { wake.receive() }
            }
        }
    }

    /** Stops following the server. It keeps this client for a minute, so [start] soon after resumes it. */
    @Synchronized
    fun stop() {
        loop?.cancel()
        loop = null
        connection?.drop()
        connection = null
        _state.update { it.copy(link = Link.Connecting) }
    }

    private suspend fun runConnection(onReady: () -> Unit) = coroutineScope {
        val connection = RexConnection.open(http, url, info, reconnectToken, openTimeout)
        this@RexHost.connection = connection
        reconnectToken = connection.nextReconnectToken
        readPanes.clear()
        try {
            val bootstrap = connection.call("session.bootstrap") {
                put("event_scope", "all")
                putJsonArray("attach_session_ids") {}
            }
            val refs = (bootstrap.payload["attach_all"] as? JsonObject)?.get("sessions")
            val order = if (refs is JsonArray) RexJson.decodeFromJsonElement(ListOfSessions, refs).map { it.id } else emptyList()
            _state.update { old ->
                val sessions = old.sessions.filter { it.id in order }
                val blocks = sessions.flatMap { it.terminals }.map { it.id }.toSet()
                old.copy(sessions = sessions, panes = old.panes.filterKeys { it in blocks })
            }
            val reads = order.map { launch { readSession(this@coroutineScope, connection, it, order) } }
            launch {
                reads.forEach { it.join() }
                _state.update { it.copy(link = Link.Up, loaded = true, clientId = connection.clientId) }
                onReady()
                for (pane in unreleased.toList()) giveBack(pane)
            }
            for (event in connection.events) {
                if (event.seq > bootstrap.seq) apply(this, connection, event)
            }
        } finally {
            if (this@RexHost.connection === connection) this@RexHost.connection = null
            connection.drop()
        }
    }

    private fun apply(scope: CoroutineScope, connection: RexConnection, event: Event) {
        val block = event.blockId
        when (event.type) {
            "session_created" -> {
                val id = (event.payload["session"] as? JsonObject)?.text("session_id") ?: return
                scope.launch { readSession(scope, connection, id) }
            }

            "session_destroyed" -> {
                val blocks = state.value.session(event.sessionId ?: return)?.terminals.orEmpty().map { it.id }.toSet()
                readPanes -= blocks
                _state.update { state -> state.copy(sessions = state.sessions.filter { it.id != event.sessionId }, panes = state.panes - blocks) }
            }

            "session_view_changed", "session_label_changed" -> {
                val id = event.sessionId ?: return
                val revision = event.payload.text("revision")?.toLongOrNull()
                val current = state.value.session(id)?.revision ?: -1
                if (revision == null || revision > current) scope.launch { readSession(scope, connection, id) }
            }

            "desktop_notification" -> {
                val pane = PaneId(event.sessionId ?: return, block ?: return)
                _notices.tryEmit(Notice(pane, event.payload.text("title").orEmpty(), event.payload.text("body").orEmpty()))
            }

            "block_closed" -> {
                readPanes -= block ?: return
                _state.update { it.copy(panes = it.panes - block) }
                // A tab moved to another session closes in the old one and goes on in the new one.
                val home = state.value.sessions.firstOrNull { it.id != event.sessionId && it.windowOf(block) != null } ?: return
                if (readPanes.add(block)) scope.launch { readPane(connection, home.id, block) }
            }

            "title_changed" -> updatePane(block, "title") { it.copy(title = event.payload.text("title").orEmpty()) }

            "process_changed" -> updatePane(block, "process") { pane ->
                val process = (event.payload["foreground"] as? JsonObject)?.let { RexJson.decodeFromJsonElement(ProcessInfo.serializer(), it) }
                pane.copy(process = process ?: pane.process)
            }

            "program_status_changed" -> {
                val record = event.payload["record"] as? JsonObject ?: return
                val status = RexJson.decodeFromJsonElement(ProgramStatus.serializer(), record)
                updatePane(block, "program_status") { it.copy(statuses = it.statuses + (status.id to status)) }
            }

            "program_status_removed" -> {
                val ids = (event.payload["ids"] as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty()
                updatePane(block, "program_status") { it.copy(statuses = it.statuses - ids.toSet()) }
            }
        }
    }

    private fun updatePane(block: String?, fact: String, change: (Pane) -> Pane) {
        block ?: return
        stamps.merge("$block/$fact", 1, Int::plus)
        _state.update { it.copy(panes = it.panes + (block to change(it.panes[block] ?: Pane()))) }
    }

    /** [order] is given for the first read of a connection, which waits for the panes too. */
    private suspend fun readSession(scope: CoroutineScope, connection: RexConnection, id: String, order: List<String>? = null) {
        val view = try {
            RexJson.decodeFromJsonElement(SessionView.serializer(), connection.call("session.view") { put("session_id", id) }.payload)
        } catch (_: RexCallException) {
            return
        }
        _state.update { state ->
            val old = state.session(id)
            when {
                old == null -> {
                    val sessions = state.sessions + view
                    state.copy(sessions = if (order == null) sessions else sessions.sortedBy { order.indexOf(it.id) })
                }
                old.revision > view.revision -> state
                else -> state.copy(sessions = state.sessions.map { if (it.id == id) view else it })
            }
        }
        val reads = view.terminals.filter { readPanes.add(it.id) }.map { block -> scope.launch { readPane(connection, id, block.id) } }
        if (order != null) reads.forEach { it.join() }
    }

    private suspend fun readPane(connection: RexConnection, session: String, block: String) {
        // A title event carries the whole title, so one that came meanwhile is newer than the read.
        read(connection, session, block, "title", TitleReply.serializer()) { pane, reply, isCurrent ->
            if (isCurrent) pane.copy(title = reply.title) else pane
        }
        // Events never carry the home folder, so it counts even when the process is out of date.
        read(connection, session, block, "process", ProcessReply.serializer()) { pane, reply, isCurrent ->
            pane.copy(process = if (isCurrent) reply.foreground else pane.process, home = reply.home)
        }
        // A status event carries one record of many, so after one the rest has to be read again.
        repeat(STATUS_READS) {
            val isDone = read(connection, session, block, "program_status", StatusReply.serializer()) { pane, reply, isCurrent ->
                if (isCurrent) pane.copy(statuses = reply.records.orEmpty().associateBy { it.id }) else pane
            }
            if (isDone) return
        }
    }

    /** Reads one fact of a pane. Returns false if an event changed it meanwhile. */
    private suspend fun <T> read(
        connection: RexConnection,
        session: String,
        block: String,
        fact: String,
        reply: DeserializationStrategy<T>,
        change: (Pane, T, isCurrent: Boolean) -> Pane,
    ): Boolean {
        val stamp = stamps["$block/$fact"]
        val value = try {
            RexJson.decodeFromJsonElement(reply, connection.callBlock(fact, session, block).payload)
        } catch (_: RexCallException) {
            return true
        }
        val isCurrent = stamps["$block/$fact"] == stamp
        if (block in readPanes) _state.update { it.copy(panes = it.panes + (block to change(it.panes[block] ?: Pane(), value, isCurrent))) }
        return isCurrent
    }

    internal fun connected(): RexConnection = connection ?: throw IOException("not connected")

    private suspend fun call(method: String, arguments: JsonObjectBuilder.() -> Unit): Reply = connected().call(method, arguments)

    private suspend fun callPane(method: String, pane: PaneId, arguments: JsonObjectBuilder.() -> Unit = {}): Reply =
        connected().callBlock(method, pane.session, pane.block, arguments)

    /** Creates a session with one shell and returns its terminal. */
    suspend fun newSession(name: String?): PaneId {
        val reply = call("session.create") {
            if (!name.isNullOrBlank()) put("label", name)
            putJsonArray("initial_windows") { add(shell(null)) }
        }.payload
        val window = (reply["initial_windows"] as JsonArray).first() as JsonObject
        return PaneId(reply.text("session_id")!!, window.firstBlock())
    }

    /** Opens a shell in a new tab, in [folder] if it is given. */
    suspend fun newTab(session: String, folder: String?): PaneId {
        val reply = call("session.new_window") {
            put("session_id", session)
            shell(folder).forEach { (key, value) -> put(key, value) }
        }.payload
        return PaneId(session, reply.firstBlock())
    }

    private fun JsonObject.firstBlock() = ((this["block_ids"] as JsonArray).first() as JsonPrimitive).content

    suspend fun split(pane: PaneId, direction: String) {
        val folder = state.value.panes[pane.block]?.process?.cwd
        call("session.new_split") {
            put("session_id", pane.session)
            put("anchor_id", pane.block)
            put("direction", direction)
            put("side", "after")
            shell(folder).forEach { (key, value) -> put(key, value) }
        }
    }

    suspend fun renameSession(session: String, name: String) {
        call("session.set_label") { put("session_id", session); put("label", name) }
    }

    /** Names the tab [pane] is in. An empty name brings back the one Rex made up. */
    suspend fun renameTab(pane: PaneId, name: String) {
        val window = state.value.session(pane.session)?.windowOf(pane.block) ?: return
        call("session.set_window_label") { put("session_id", pane.session); put("window_id", window.id); put("label", name) }
    }

    /** Closes a pane. Its program keeps running for [UNDO_SECONDS], so [undoClose] can bring it back. */
    suspend fun closePane(pane: PaneId) {
        attach(pane.session)
        call("block.close") { put("session_id", pane.session); put("block_id", pane.block); put("undoable_for_secs", UNDO_SECONDS) }
    }

    /** Closes a session, which [undoClose] can bring back like a pane. */
    suspend fun closeSession(session: String) {
        attach(session)
        call("session.destroy") { put("session_id", session); put("undoable_for_secs", UNDO_SECONDS) }
    }

    /** Reopens what this device closed last, and returns the pane to show. */
    suspend fun undoClose(): PaneId? {
        val reply = call("client.undo_close") {}.payload
        return PaneId(reply.text("session_id") ?: return null, reply.text("block_id") ?: return null)
    }

    /** Streams, ownership and undo all need this, which listening to every session doesn't include. */
    internal suspend fun attach(session: String) {
        call("session.attach") { put("session_id", session) }
    }

    /** Makes a pane fit this device: at once, or with [take] false only if no other device has it. */
    internal suspend fun own(pane: PaneId, take: Boolean) = ownership.withLock {
        unreleased -= pane
        attach(pane.session)
        call("session.own_block") {
            put("session_id", pane.session)
            putJsonArray("block_ids") { add(pane.block) }
            put("mode", if (take) "take" else "request")
        }
    }

    /** Gives a pane back to the computer. If that fails, the next connection does it. */
    suspend fun release(pane: PaneId) {
        unreleased += pane
        try {
            within(RELEASE_TIMEOUT) { giveBack(pane) }
        } catch (_: IOException) {
            // It stays in `unreleased`.
        }
    }

    private suspend fun giveBack(pane: PaneId) = ownership.withLock {
        // It may have been claimed again while this waited.
        if (pane !in unreleased) return@withLock
        try {
            attach(pane.session)
            call("session.disown_block") {
                put("session_id", pane.session)
                putJsonArray("block_ids") { add(pane.block) }
            }
        } catch (_: RexCallException) {
            // The pane or its session is gone, so there is nothing to give back.
        }
        unreleased -= pane
    }

    suspend fun zoom(pane: PaneId, zoom: Boolean) {
        call("session.zoom_block") { put("session_id", pane.session); put("block_id", pane.block); put("zoom", zoom) }
    }

    suspend fun clear(pane: PaneId) {
        callPane("clear", pane)
    }

    /** Types one line into a pane, then Enter once the program has taken it in. */
    suspend fun sendLine(pane: PaneId, line: String) {
        callPane("write", pane) { put("data", line) }
        delay(ENTER_DELAY)
        callPane("write", pane) { put("data", "\r") }
    }

    /** A terminal's live screen as escape sequences, for previews. */
    suspend fun screen(pane: PaneId): String {
        val reply = callPane("format", pane) {
            put("format", "vt")
            put("trim", true)
            putJsonObject("area") {
                putJsonObject("from") { put("tag", "active"); put("x", 0); put("y", 0) }
            }
        }
        return RexJson.decodeFromJsonElement(FormatReply.serializer(), reply.payload).content
    }

    fun terminal(pane: PaneId) = TerminalStream(http, url, this, pane)

    companion object {
        /** Programs that read keys one by one need this long to take in a line before Enter. */
        val ENTER_DELAY = 80.milliseconds
        private val RELEASE_TIMEOUT = 3.seconds
        private const val UNDO_SECONDS = 60
        private const val STATUS_READS = 4
        private const val SHELL = "$TERMINAL.shell"
        private val ListOfSessions = ListSerializer(SessionRef.serializer())

        private fun shell(folder: String?) = buildJsonObject {
            putJsonObject("layout") {
                putJsonObject("block") {
                    put("flavor", SHELL)
                    if (folder != null) putJsonObject("options") { put("cwd", folder) }
                }
            }
        }
    }
}
