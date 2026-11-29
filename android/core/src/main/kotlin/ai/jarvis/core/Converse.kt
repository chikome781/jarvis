package ai.jarvis.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** POST /api/converse — one spoken turn (v3.0). */
@Serializable
data class ConverseRequest(
    val utterance: String,
    val history: List<Turn> = emptyList(),
    val locale: String = "fa-IR",
    val userName: String = "عرفان",
)

@Serializable
data class ConverseResponse(
    @SerialName("reply_text") val replyText: String = "",
    val intent: String = "chat",            // "chat" | "task"
    @SerialName("task_goal") val taskGoal: String = "",
    @SerialName("end_conversation") val endConversation: Boolean = false,
    val requestId: String? = null,
    val model: String? = null,
) {
    val isTask: Boolean get() = intent == "task" && taskGoal.isNotBlank()
}

/** What the conversation needs from the network (BridgeClient implements it). */
interface Conversant {
    suspend fun converse(request: ConverseRequest): ConverseResponse
}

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
