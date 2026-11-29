package ai.jarvis.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.util.Log
import ai.jarvis.core.voice.Endpointer
import ai.jarvis.core.voice.Wav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * v3.1 — records one utterance in the app itself (16 kHz mono PCM) and ends
 * it on silence, so the audio can go to the server (Gemini STT) instead of
 * Samsung/Google's recognizer, which turned Persian into English garbage.
 *
 * The microphone is open only for the duration of one utterance; nothing is
 * recorded between turns.
 */
object AudioCapture {

    const val SAMPLE_RATE = 16_000
    private const val TAG = "JarvisCapture"
    private const val PRE_ROLL_MS = 300
    private const val TAIL_KEEP_MS = 250

    sealed class Result {
        /** A finished utterance as a WAV file (bytes) and its speech length. */
        class Audio(val wav: ByteArray, val durationMs: Int, val speechMs: Int) : Result()
        data object NoSpeech : Result()
        data class Error(val message: String) : Result()
    }

    private val _level = MutableStateFlow(0f)
    /** 0..1 microphone level while recording, for the orb animation. */
    val level: StateFlow<Float> = _level.asStateFlow()

    private val _speaking = MutableStateFlow(false)
    /** True once the end-pointer has heard speech in the current recording. */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /**
     * Records until the user stops talking. Cancellable: cancelling the
     * coroutine releases the microphone within one 20 ms frame.
     */
    @SuppressLint("MissingPermission")
    suspend fun recordUtterance(
        startTimeoutMs: Int = 7_000,
        endSilenceMs: Int = 900,
        maxMs: Int = 20_000,
        onSpeechStart: () -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        val ep = Endpointer(startTimeoutMs = startTimeoutMs, endSilenceMs = endSilenceMs, maxMs = maxMs)
        val frame = ShortArray(ep.frameSamples)
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, frame.size * 2 * 16),
            )
        } catch (e: Exception) {
            return@withContext Result.Error("Microphone unavailable: ${e.message}")
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return@withContext Result.Error("میکروفون باز نشد (شاید برنامه‌ی دیگری از آن استفاده می‌کند).")
        }
        val ns = if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
        val preRoll = ArrayDeque<ShortArray>()
        val preRollFrames = PRE_ROLL_MS / ep.frameMs
        val out = ShortArrayBuilder(SAMPLE_RATE * 6)
        var lastVoicedEnd = 0
        _speaking.value = false
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            record.startRecording()
            while (true) {
                coroutineContext.ensureActive()
                var got = 0
                while (got < frame.size) {
                    val n = record.read(frame, got, frame.size - got)
                    if (n < 0) return@withContext Result.Error("خطای میکروفون ($n)")
                    got += n
                }
                val ev = ep.offer(frame)
                _level.value = ep.level()
                if (!ep.speechStarted && ev != Endpointer.Event.END && ev != Endpointer.Event.MAX) {
                    preRoll.addLast(frame.copyOf())
                    while (preRoll.size > preRollFrames) preRoll.removeFirst()
                } else {
                    if (ev == Endpointer.Event.SPEECH_START) {
                        _speaking.value = true
                        onSpeechStart()
                        preRoll.forEach { out.add(it) }
                        preRoll.clear()
                    }
                    out.add(frame)
                    if (ep.lastRms > ep.threshold()) lastVoicedEnd = out.size
                }
                when (ev) {
                    Endpointer.Event.NO_SPEECH -> return@withContext Result.NoSpeech
                    Endpointer.Event.END, Endpointer.Event.MAX -> {
                        val keep = minOf(out.size, lastVoicedEnd + SAMPLE_RATE * TAIL_KEEP_MS / 1000)
                        val pcm = out.toArray()
                        val wav = Wav.encode(pcm, keep, SAMPLE_RATE)
                        return@withContext Result.Audio(wav, keep * 1000 / SAMPLE_RATE, ep.speechMs)
                    }
                    else -> Unit
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Result.NoSpeech
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "record failed", e)
            Result.Error("خطای میکروفون: ${e.message}")
        } finally {
            runCatching { record.stop() }
            runCatching { ns?.release() }
            runCatching { record.release() }
            _level.value = 0f
            _speaking.value = false
        }
    }

    /** Growable short buffer without boxing. */
    private class ShortArrayBuilder(initial: Int) {
        private var buf = ShortArray(initial)
        var size = 0
            private set
        fun add(a: ShortArray) {
            if (size + a.size > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + a.size))
            System.arraycopy(a, 0, buf, size, a.size)
            size += a.size
        }
        fun toArray(): ShortArray = buf
    }
}
