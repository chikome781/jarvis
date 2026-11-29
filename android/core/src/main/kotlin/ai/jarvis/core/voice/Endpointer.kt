package ai.jarvis.core.voice

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v3.1 — energy-based voice activity detection and end-pointing for the
 * in-app recorder (16 kHz mono PCM, 20 ms frames).
 *
 * The phone records the utterance itself and sends the audio to the server
 * (Gemini STT), so it has to decide on its own when the user started and
 * stopped talking:
 *   - an adaptive noise floor (calibrated in the first 200 ms, then tracked
 *     while nobody speaks), so a quiet room and a car both work;
 *   - speech = a frame clearly above the floor; the utterance starts after
 *     [startFrames] voiced frames in a row and ends after [endSilenceMs] of
 *     non-speech once at least [minSpeechMs] of speech was heard;
 *   - no speech within [startTimeoutMs] → NO_SPEECH, longer than [maxMs] → MAX.
 * Pure Kotlin, unit tested on the JVM.
 */
class Endpointer(
    val sampleRate: Int = 16_000,
    val frameMs: Int = 20,
    var startTimeoutMs: Int = 7_000,
    var endSilenceMs: Int = 900,
    var maxMs: Int = 15_000,
    var minSpeechMs: Int = 240,
    private val startFrames: Int = 3,
    private val absMinRms: Double = 180.0,
    private val ratio: Double = 2.8,
) {
    enum class Event { NONE, SPEECH_START, END, NO_SPEECH, MAX }

    val frameSamples: Int get() = sampleRate * frameMs / 1000

    var noiseFloor = 0.0
        private set
    var lastRms = 0.0
        private set
    var speechStarted = false
        private set
    var speechMs = 0
        private set

    private var elapsedMs = 0
    private var calibFrames = 0
    private var calibSum = 0.0
    private var voicedRun = 0
    private var silenceRunMs = 0
    private var finished = false

    fun reset() {
        noiseFloor = 0.0; lastRms = 0.0; speechStarted = false; speechMs = 0
        elapsedMs = 0; calibFrames = 0; calibSum = 0.0; voicedRun = 0; silenceRunMs = 0; finished = false
    }

    /** Threshold a frame must exceed to count as speech. */
    fun threshold(): Double = max(absMinRms, noiseFloor * ratio)

    /** Level 0..1 for UI (log-scaled RMS). */
    fun level(): Float = (((20 * log10(max(lastRms, 1.0))) - 30.0) / 50.0).coerceIn(0.0, 1.0).toFloat()

    /** Feeds one frame (any length; normally [frameSamples]). */
    fun offer(frame: ShortArray, length: Int = frame.size): Event {
        if (finished) return Event.NONE
        val rms = rms(frame, length)
        lastRms = rms
        val ms = length * 1000 / sampleRate
        elapsedMs += ms

        // Calibration: the first ~200 ms set the floor (the user rarely speaks
        // in the first instant after the beep/greeting).
        if (calibFrames < CALIB_FRAMES && !speechStarted) {
            // The quietest early frame is the floor estimate (robust when the
            // user starts talking immediately).
            noiseFloor = if (calibFrames == 0) rms else min(noiseFloor, rms)
            calibFrames++
            calibSum += rms
        }

        val voiced = rms > threshold()
        var ev = Event.NONE
        if (!speechStarted) {
            if (voiced) {
                voicedRun++
                if (voicedRun >= startFrames) {
                    speechStarted = true
                    speechMs = voicedRun * frameMs
                    silenceRunMs = 0
                    ev = Event.SPEECH_START
                }
            } else {
                voicedRun = 0
                noiseFloor = noiseFloor * 0.95 + rms * 0.05
            }
            if (ev == Event.NONE) return timeouts()
            return ev
        }

        if (voiced) {
            speechMs += ms
            silenceRunMs = 0
        } else {
            silenceRunMs += ms
            // Track a rising floor slowly (e.g. a car starting) without
            // swallowing speech.
            noiseFloor = min(noiseFloor * 0.995 + rms * 0.005, max(noiseFloor, rms))
        }
        if (elapsedMs >= maxMs) { finished = true; return Event.MAX }
        if (silenceRunMs >= endSilenceMs) {
            if (speechMs >= minSpeechMs) { finished = true; return Event.END }
            // A click or a cough: forget it and keep waiting.
            speechStarted = false
            speechMs = 0
            voicedRun = 0
            silenceRunMs = 0
        }
        return timeouts()
    }

    private fun timeouts(): Event {
        if (!speechStarted && elapsedMs >= startTimeoutMs) { finished = true; return Event.NO_SPEECH }
        if (elapsedMs >= maxMs) { finished = true; return if (speechStarted) Event.MAX else Event.NO_SPEECH }
        return Event.NONE
    }

    companion object {
        private const val CALIB_FRAMES = 10

        fun rms(frame: ShortArray, length: Int = frame.size): Double {
            if (length <= 0) return 0.0
            var sum = 0.0
            for (i in 0 until length) { val v = frame[i].toDouble(); sum += v * v }
            return sqrt(sum / length)
        }
    }
}

/** 16-bit PCM → WAV container. */
object Wav {
    fun encode(pcm: ShortArray, length: Int = pcm.size, sampleRate: Int = 16_000): ByteArray {
        val dataLen = length * 2
        val out = ByteArray(44 + dataLen)
        fun str(o: Int, s: String) { for (i in s.indices) out[o + i] = s[i].code.toByte() }
        fun i32(o: Int, v: Int) { out[o] = v.toByte(); out[o + 1] = (v shr 8).toByte(); out[o + 2] = (v shr 16).toByte(); out[o + 3] = (v shr 24).toByte() }
        fun i16(o: Int, v: Int) { out[o] = v.toByte(); out[o + 1] = (v shr 8).toByte() }
        str(0, "RIFF"); i32(4, 36 + dataLen); str(8, "WAVE")
        str(12, "fmt "); i32(16, 16); i16(20, 1); i16(22, 1); i32(24, sampleRate); i32(28, sampleRate * 2); i16(32, 2); i16(34, 16)
        str(36, "data"); i32(40, dataLen)
        var o = 44
        for (i in 0 until length) { val v = pcm[i].toInt(); out[o] = v.toByte(); out[o + 1] = (v shr 8).toByte(); o += 2 }
        return out
    }

    /** Reads a 16-bit mono PCM WAV (tests, enrollment fixtures). */
    fun decode(bytes: ByteArray): Pair<ShortArray, Int> {
        fun u32(o: Int) = (bytes[o].toInt() and 0xff) or ((bytes[o + 1].toInt() and 0xff) shl 8) or
            ((bytes[o + 2].toInt() and 0xff) shl 16) or ((bytes[o + 3].toInt() and 0xff) shl 24)
        fun u16(o: Int) = (bytes[o].toInt() and 0xff) or ((bytes[o + 1].toInt() and 0xff) shl 8)
        var off = 12
        var rate = 16_000
        while (off + 8 <= bytes.size) {
            val id = String(bytes, off, 4, Charsets.US_ASCII)
            val size = u32(off + 4)
            if (id == "fmt ") rate = u32(off + 12).also { require(u16(off + 22) == 16) { "16-bit PCM only" } }
            if (id == "data") {
                val n = minOf(size, bytes.size - off - 8) / 2
                val s = ShortArray(n) { i -> u16(off + 8 + i * 2).toShort() }
                return s to rate
            }
            off += 8 + size + (size and 1)
        }
        error("no data chunk")
    }
}
