package ai.jarvis.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable(with = SessionStateSerializer::class)
data class SessionState(
    @SerialName("current_task") val currentTask: String? = null,
    @SerialName("last_result") val lastResult: String? = null,
    @SerialName("last_step") val lastStep: String? = null,
)

object SessionStateSerializer : kotlinx.serialization.KSerializer<SessionState> {
    override val descriptor = kotlinx.serialization.json.JsonObject.serializer().descriptor
    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: SessionState) {
        val obj = kotlinx.serialization.json.JsonObject(mapOf(
            "current_task" to (value.currentTask?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull),
            "last_result" to (value.lastResult?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull),
            "last_step" to (value.lastStep?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull),
        ))
        encoder.encodeSerializableValue(kotlinx.serialization.json.JsonObject.serializer(), obj)
    }
    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): SessionState {
        val obj = decoder.decodeSerializableValue(kotlinx.serialization.json.JsonObject.serializer())
        fun str(k: String) = (obj[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
        return SessionState(str("current_task"), str("last_result"), str("last_step"))
    }
}

/** POST /api/converse — one spoken turn (v3.0). */
@Serializable
data class ConverseRequest(
    val utterance: String = "",
    val history: List<Turn> = emptyList(),
    val locale: String = "fa-IR",
    val userName: String = "عرفان",
    /** v3.1: base64 WAV recorded on the phone; the server transcribes AND answers. */
    val audio: String? = null,
    val audioMime: String? = null,
    @SerialName("session_state") val sessionState: SessionState? = null,
)

@Serializable
data class ConverseResponse(
    @SerialName("reply_text") val replyText: String = "",
    val intent: String = "chat",            // "chat" | "task"
    @SerialName("task_goal") val taskGoal: String = "",
    @SerialName("end_conversation") val endConversation: Boolean = false,
    val requestId: String? = null,
    val model: String? = null,
    /** v3.1 (audio turns): what the server heard, its language, and whether it heard nothing. */
    val transcript: String? = null,
    val lang: String? = null,
    val empty: Boolean = false,
) {
    val isTask: Boolean get() = intent == "task" && taskGoal.isNotBlank()
}

/** What the conversation needs from the network (BridgeClient implements it). */
interface Conversant {
    suspend fun converse(request: ConverseRequest): ConverseResponse
}

/** POST /api/stt response (v3.1). */
@Serializable
data class SttResponse(
    val transcript: String = "",
    val lang: String = "",
    val empty: Boolean = false,
    val requestId: String? = null,
    val model: String? = null,
)

/**
 * The conversation's memory for one session: the last turns, capped, in the
 * shape both /api/converse and the agent loop accept.
 */
class ConversationHistory(private val maxTurns: Int = 16) {
    private val turns = ArrayDeque<Turn>()
    fun add(role: String, content: String) {
        if (content.isBlank()) return
        turns.addLast(Turn(role, content.take(2000)))
        while (turns.size > maxTurns) turns.removeFirst()
    }
    fun recent(n: Int = 12): List<Turn> = turns.toList().takeLast(n)
    fun clear() = turns.clear()
    val size: Int get() = turns.size
}
