package ai.jarvis.core.voice

/**
 * v3.3 — who owns the audio path: Jarvis's voice or the microphone.
 *
 * The microphone may open only after the speaker has finished AND a short
 * settle time has passed (the loudspeaker / Bluetooth tail is still audible for
 * ~100-250 ms after MediaPlayer/TTS report completion). If the recorder starts
 * inside that tail, its first 200 ms — which the end-pointer uses to learn the
 * room's noise floor — are Jarvis's own voice, the floor comes out as loud as
 * speech, and the user's words are not "heard" until he pauses and starts over.
 */
class ListenGate(private val settleMs: Long = 220L) {

    enum class State { IDLE, SPEAKING, SETTLING, LISTENING, THINKING }

    var state: State = State.IDLE
        private set
    private var settleUntil = 0L

    @Synchronized fun onSpeakStart() { state = State.SPEAKING }

    @Synchronized fun onSpeakEnd(now: Long) {
        state = State.SETTLING
        settleUntil = now + settleMs
    }

    /** True when the recorder may be started now. */
    @Synchronized fun micAllowed(now: Long): Boolean = when (state) {
        State.SPEAKING -> false
        State.SETTLING -> now >= settleUntil
        else -> true
    }

    /** How long to wait before opening the mic (0 = now). Long.MAX_VALUE while speaking. */
    @Synchronized fun waitMs(now: Long): Long = when (state) {
        State.SPEAKING -> Long.MAX_VALUE
        State.SETTLING -> (settleUntil - now).coerceAtLeast(0)
        else -> 0
    }

    /** Called when the recorder actually started. Refuses while Jarvis is speaking. */
    @Synchronized fun onMicOpen(now: Long): Boolean {
        if (!micAllowed(now)) return false
        state = State.LISTENING
        return true
    }

    @Synchronized fun onUtteranceEnd() { state = State.THINKING }
    @Synchronized fun reset() { state = State.IDLE; settleUntil = 0 }
}

/**
 * v3.3 — fixed-size ring of the most recent audio frames before speech was
 * detected, so the first syllable (which is what triggers detection, ~60 ms
 * late) is part of the recording.
 */
class PreRollRing(private val capacityFrames: Int) {
    private val frames = arrayOfNulls<ShortArray>(capacityFrames.coerceAtLeast(1))
    private var start = 0
    var size = 0
        private set

    fun push(frame: ShortArray) {
        val copy = frame.copyOf()
        if (size < frames.size) {
            frames[(start + size) % frames.size] = copy
            size++
        } else {
            frames[start] = copy
            start = (start + 1) % frames.size
        }
    }

    /** Oldest first, then cleared. */
    fun drain(): List<ShortArray> {
        val out = List(size) { frames[(start + it) % frames.size]!! }
        clear()
        return out
    }

    fun clear() { start = 0; size = 0; frames.fill(null) }
}

/**
 * v3.3 — when the hands-free conversation keeps listening after a turn.
 *
 * v3.1/3.2 always re-opened the mic for up to 20 s after every answer, so one
 * tap on the mic turned into an always-listening conversation. Default now:
 * one command per tap / wake word; listen again only when Jarvis asked a
 * question (or the task is waiting for an answer), or when the user turned on
 * "continuous conversation" in Settings.
 */
object TurnPolicy {
    fun asksQuestion(reply: String): Boolean {
        val t = reply.trim().trimEnd('.', '!', ' ', '…', '«', '»', '"')
        return t.endsWith("?") || t.endsWith("؟")
    }

    fun keepListening(continuous: Boolean, reply: String, waitingForUser: Boolean = false): Boolean =
        continuous || waitingForUser || asksQuestion(reply)
}
