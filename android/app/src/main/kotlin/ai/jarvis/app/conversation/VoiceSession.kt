package ai.jarvis.app.conversation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared, observable state of the hands-free voice mode, read by the
 * notification, the floating pill and the main screen.
 */
object VoiceSession {

    enum class Phase(val label: String) {
        OFF("خاموش"),
        WAITING("منتظر «Hey Jarvis»"),
        GREETING("بله؟"),
        LISTENING("گوش می‌دم…"),
        THINKING("دارم فکر می‌کنم…"),
        SPEAKING("دارم حرف می‌زنم…"),
        ACTING("در حال انجام کار…"),
    }

    data class State(val phase: Phase = Phase.OFF, val detail: String = "")

    data class Line(val fromUser: Boolean, val text: String)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _lines = MutableStateFlow<List<Line>>(emptyList())
    /** The spoken transcript of the current/last conversation. */
    val lines: StateFlow<List<Line>> = _lines.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun set(phase: Phase, detail: String = "") { _state.value = State(phase, detail) }
    fun add(fromUser: Boolean, text: String) {
        if (text.isBlank()) return
        _lines.value = (_lines.value + Line(fromUser, text)).takeLast(60)
    }
    fun clearLines() { _lines.value = emptyList() }
    fun error(msg: String?) { _error.value = msg }

    /** Pill / notification text for a state. */
    fun describe(s: State): String = when (s.phase) {
        Phase.ACTING -> if (s.detail.isNotBlank()) "⚙ ${s.detail}" else "⚙ ${s.phase.label}"
        Phase.LISTENING -> if (s.detail.isNotBlank()) "🎙 ${s.detail}" else "🎙 ${s.phase.label}"
        Phase.THINKING -> "… ${s.phase.label}"
        Phase.SPEAKING -> if (s.detail.isNotBlank()) "🔊 ${s.detail}" else "🔊 ${s.phase.label}"
        else -> s.phase.label
    }
}
