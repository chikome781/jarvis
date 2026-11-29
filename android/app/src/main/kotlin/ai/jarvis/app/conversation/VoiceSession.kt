package ai.jarvis.app.conversation

import ai.jarvis.app.ui.UiLang
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared, observable state of the conversation (voice and typed), read by the
 * main screen, the assistant overlay, the floating pill and the notification.
 * v3.1: it is also the single transcript store for the main screen.
 */
object VoiceSession {

    enum class Phase(val fa: String, val en: String) {
        OFF("آماده", "Ready"),
        WAITING("منتظر «Hey Jarvis»", "Waiting for “Hey Jarvis”"),
        GREETING("بله؟", "Yes?"),
        LISTENING("گوش می‌دم…", "Listening…"),
        THINKING("دارم فکر می‌کنم…", "Thinking…"),
        SPEAKING("دارم حرف می‌زنم…", "Speaking…"),
        ACTING("در حال انجام…", "Working…"),
        ;

        val label: String get() = if (UiLang.isFa()) fa else en
        val active: Boolean get() = this != OFF && this != WAITING
    }

    data class State(val phase: Phase = Phase.OFF, val detail: String = "")

    enum class Kind { USER, JARVIS, STEP, ERROR }

    data class Line(val kind: Kind, val text: String, val id: Long = nextId()) {
        val fromUser: Boolean get() = kind == Kind.USER
    }

    private var counter = 0L
    @Synchronized private fun nextId() = ++counter

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _lines = MutableStateFlow<List<Line>>(emptyList())
    /** The transcript shown on the main screen and in the overlay. */
    val lines: StateFlow<List<Line>> = _lines.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** True while an assistant overlay (side key / assist gesture) is showing. */
    val overlayVisible = MutableStateFlow(false)

    fun set(phase: Phase, detail: String = "") { _state.value = State(phase, detail) }

    fun add(fromUser: Boolean, text: String) = add(if (fromUser) Kind.USER else Kind.JARVIS, text)

    fun add(kind: Kind, text: String) {
        if (text.isBlank()) return
        _lines.value = (_lines.value + Line(kind, text.trim())).takeLast(120)
    }

    fun clearLines() { _lines.value = emptyList() }
    fun error(msg: String?) { _error.value = msg }

    /** Pill / notification text for a state. */
    fun describe(s: State): String = when (s.phase) {
        Phase.ACTING, Phase.LISTENING, Phase.SPEAKING -> s.detail.ifBlank { s.phase.label }
        else -> s.phase.label
    }
}
