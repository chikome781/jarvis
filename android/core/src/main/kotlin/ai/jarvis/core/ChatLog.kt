package ai.jarvis.core

import kotlinx.serialization.Serializable

/**
 * v3.3 — the ONE conversation store, shared by the in-app chat (AgentViewModel)
 * and the hands-free voice service (VoiceAssistantService, side key, overlay).
 *
 * v3.2 kept the transcript only in memory (VoiceSession) and the model history
 * in two separate lists, so whatever was done by voice from outside the app
 * was missing from the chat after One UI killed the process, and the typed
 * chat never knew about it. Every line and every model turn now goes through
 * this log, which writes itself to storage on each change and is read back
 * when the process starts.
 */
@Serializable
data class ChatLine(val kind: String, val text: String, val at: Long = 0L, val source: String = "app")

@Serializable
data class ChatState(val lines: List<ChatLine> = emptyList(), val turns: List<Turn> = emptyList())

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
