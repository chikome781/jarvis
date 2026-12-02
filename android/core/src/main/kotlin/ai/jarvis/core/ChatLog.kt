package ai.jarvis.core

import ai.jarvis.core.voice.VoiceIntents
import kotlinx.serialization.Serializable

@Serializable
data class ChatLine(val kind: String, val text: String, val at: Long = 0L, val source: String = "app")

@Serializable
data class ChatState(
    val lines: List<ChatLine> = emptyList(),
    val turns: List<Turn> = emptyList(),
    val lastTaskGoal: String = "",
    val lastTaskAt: Long = 0L,
    val lastTaskResult: String = "",
    val sessionState: SessionState = SessionState(),
)

interface ChatStorage {
    fun load(): String?
    fun save(json: String)
}

class ChatLog(
    private val storage: ChatStorage,
    private val maxLines: Int = 200,
    private val maxTurns: Int = 24,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var state: ChatState = runCatching {
        storage.load()?.takeIf { it.isNotBlank() }?.let { JarvisJson.decodeFromString(ChatState.serializer(), it) }
    }.getOrNull() ?: ChatState()

    val lines: List<ChatLine> @Synchronized get() = state.lines
    val turns: List<Turn> @Synchronized get() = state.turns
    val lastTaskGoal: String @Synchronized get() = state.lastTaskGoal
    val lastTaskAt: Long @Synchronized get() = state.lastTaskAt
    val sessionState: SessionState @Synchronized get() = state.sessionState

    @Synchronized
    fun addLine(kind: String, text: String, source: String = "app"): ChatLine? {
        if (text.isBlank()) return null
        val line = ChatLine(kind, text.trim(), clock(), source)
        state = state.copy(lines = (state.lines + line).takeLast(maxLines))
        persist()
        return line
    }

    @Synchronized
    fun addTurn(role: String, content: String) {
        if (content.isBlank()) return
        state = state.copy(turns = (state.turns + Turn(role, content.take(2000))).takeLast(maxTurns))
        persist()
    }

    @Synchronized
    fun beginTask(goal: String) {
        val g = goal.trim().take(200)
        state = state.copy(sessionState = state.sessionState.copy(currentTask = g, lastStep = null))
        persist()
    }

    @Synchronized
    fun recordTaskOutcome(goal: String, reason: StopReason?, lastStep: String? = null) {
        val res = when (reason) {
            StopReason.DONE -> "ok"
            StopReason.NEEDS_USER -> "waiting"
            StopReason.FAILED, StopReason.MAX_ITERATIONS -> "failed"
            null, StopReason.CANCELLED -> "abandoned"
        }
        val cleanGoal = goal.trim()
        state = state.copy(
            lastTaskGoal = cleanGoal,
            lastTaskAt = clock(),
            lastTaskResult = res,
            sessionState = SessionState(currentTask = null, lastResult = res, lastStep = lastStep?.take(120)),
        )
        persist()
    }

    @Synchronized
    fun isDuplicateTask(goal: String, windowMs: Long = 5_000L): Boolean {
        if (state.lastTaskResult != "ok") return false
        val a = VoiceIntents.normalize(goal)
        val b = VoiceIntents.normalize(state.lastTaskGoal)
        if (a.isEmpty() || a != b) return false
        val dt = clock() - state.lastTaskAt
        return dt in 0..windowMs
    }

    fun recentTurns(n: Int = 12): List<Turn> = turns.takeLast(n)

    @Synchronized
    fun clear() {
        state = ChatState()
        persist()
    }

    private fun persist() {
        runCatching { storage.save(JarvisJson.encodeToString(ChatState.serializer(), state)) }
    }
}
