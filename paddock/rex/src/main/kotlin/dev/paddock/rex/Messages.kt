package dev.paddock.rex

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The control API revision this client was written for. Your Rex server serves its guide at GET /llms.txt. */
const val API_REVISION = 41
const val TERMINAL = "com.superlogical.terminal"

/** The label of the pane that lists spaces and agents on the Mac (rex-sidebar). This app has its own lists. */
private const val SIDEBAR = "sidebar"

val RexJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

@Serializable
internal data class Incoming(
    val type: String,
    val id: String? = null,
    val seq: Long = 0,
    val payload: JsonElement? = null,
    val error: RexError? = null,
    val client: WelcomeClient? = null,
)

@Serializable
internal data class WelcomeClient(
    val id: String,
    @SerialName("reconnect_token") val reconnectToken: String,
)

@Serializable
data class RexError(val code: String, val message: String)

class RexCallException(val error: RexError) : Exception("${error.code}: ${error.message}")

data class Reply(val seq: Long, val payload: JsonObject)

/** An event with the `session_event` and `block_event` wrappers taken off. */
data class Event(
    val seq: Long,
    val type: String,
    val sessionId: String?,
    val blockId: String?,
    val payload: JsonObject,
)

@Serializable
internal data class SessionRef(@SerialName("session_id") val id: String)

@Serializable
data class SessionView(
    val revision: Long,
    @SerialName("session_id") val id: String,
    val label: String = "",
    val windows: List<WindowView>? = null,
) {
    val terminals: List<BlockView> get() = windows.orEmpty().flatMap { it.terminals }

    fun windowOf(block: String): WindowView? = windows.orEmpty().firstOrNull { window -> window.terminals.any { it.id == block } }
}

@Serializable
data class WindowView(
    @SerialName("window_id") val id: String,
    val label: String = "",
    @SerialName("tiled_zoomed_block_id") val zoomedBlockId: String? = null,
    val layers: List<LayerView>? = null,
) {
    val terminals: List<BlockView>
        get() = layers.orEmpty().flatMap { it.blocks.orEmpty() }.filter { it.creator == TERMINAL && it.label != SIDEBAR }

    /** The name a person gave the tab. Rex makes one such as `Window 3bc0e834` otherwise. */
    val name: String? get() = label.takeUnless { it.isBlank() || MADE_UP.matches(it) }

    private companion object {
        val MADE_UP = Regex("Window [0-9a-f]{8}")
    }
}

@Serializable
data class LayerView(val blocks: List<BlockView>? = null)

@Serializable
data class BlockView(
    @SerialName("block_id") val id: String,
    @SerialName("creator_name") val creator: String = "",
    val label: String? = null,
    val owner: String? = null,
)

@Serializable
data class ProcessInfo(
    val name: String = "",
    val argv0: String? = null,
    val script: String? = null,
    val cwd: String? = null,
) {
    /** The name to show: the first of script, argv0 and name that is present, without its folder. */
    val command: String
        get() = (script ?: argv0 ?: name).removePrefix("-").substringAfterLast('/')
}

/** A terminal and the session it is in. */
data class PaneId(val session: String, val block: String)

@Serializable
internal data class ProcessReply(val foreground: ProcessInfo? = null, val home: String? = null)

@Serializable
internal data class TitleReply(val title: String = "")

/** What a program says it is doing, from the least to the most pressing. */
@Serializable
enum class ProgramState {
    @SerialName("idle") IDLE,
    @SerialName("done") DONE,
    @SerialName("working") WORKING,
    @SerialName("error") FAILED,
    @SerialName("blocked") BLOCKED;

    /** The program stopped, and waits for the person to see it. */
    val needsAttention: Boolean get() = this == BLOCKED || this == FAILED || this == DONE
}

/** What a blocked program waits for. */
@Serializable
enum class Wait {
    @SerialName("permission") PERMISSION,
    @SerialName("question") QUESTION,
    @SerialName("auth") PASSWORD,
}

@Serializable
data class ProgramStatus(
    val id: String = "",
    val state: ProgramState = ProgramState.IDLE,
    val kind: Wait? = null,
    val progress: Int? = null,
    @SerialName("effective_app") val app: String? = null,
    val title: String? = null,
    val msg: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
internal data class StatusReply(val records: List<ProgramStatus>? = null)

@Serializable
internal data class FormatReply(val content: String = "", val id: Long? = null)

@Serializable
internal data class BlobReply(val data: String = "", val eof: Boolean = true)
