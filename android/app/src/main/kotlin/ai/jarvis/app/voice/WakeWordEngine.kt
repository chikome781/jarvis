package ai.jarvis.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import ai.jarvis.core.voice.WakeProfile
import ai.jarvis.core.voice.WakeTrigger
import ai.jarvis.core.voice.WakeWordDetector
import ai.jarvis.core.voice.offerPersonal

/**
 * Always-on "Hey Jarvis" listener (v3.0).
 *
 * Reads the microphone at 16 kHz on one background thread and feeds the
 * openWakeWord models (the three .onnx files in assets/wake, ~3.6 MB, Apache-2.0). No network,
 * no key. The detector is created once and kept; [start]/[stop] only open and
 * close the microphone, so pausing during a conversation is cheap.
 */
class WakeWordEngine(private val context: Context) {

    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    private var detector: WakeWordDetector? = null
    private val trigger = WakeTrigger()

    /** Last score, for the debug line in Settings. */
    @Volatile var lastScore: Float = 0f
        private set

    private fun ensureDetector(): WakeWordDetector {
        detector?.let { return it }
        val d = createDetector(context)
        detector = d
        return d
    }

    val isRunning: Boolean get() = running

    /**
     * Opens the mic and starts detecting. [onWake] runs on the audio thread
     * after the mic has been released, so the caller can start
     * SpeechRecognizer immediately.
     */
    @SuppressLint("MissingPermission")
    fun start(threshold: Float, profile: WakeProfile? = null, onWake: () -> Unit, onError: (String) -> Unit) {
        if (running) return
        running = true
        trigger.threshold = threshold
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var record: AudioRecord? = null
            var woke = false
            try {
                val d = ensureDetector()
                d.reset()
                trigger.reset()
                val minBuf = AudioRecord.getMinBufferSize(
                    WakeWordDetector.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                )
                val bufBytes = maxOf(minBuf, WakeWordDetector.CHUNK * 2 * 4)
                record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    WakeWordDetector.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes,
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    onError("میکروفون باز نشد (شاید برنامه‌ی دیگری از آن استفاده می‌کند).")
                    return@Thread
                }
                record.startRecording()
                val buf = ShortArray(WakeWordDetector.CHUNK)
                while (running) {
                    val n = record.read(buf, 0, buf.size)
                    if (n <= 0) { Thread.sleep(20); continue }
                    val score = d.accept(buf, 0, n)
                    if (score >= 0f) lastScore = score
                    if (trigger.offerPersonal(score, profile) { d.embeddingSummary() }) {
                        Log.i(TAG, "wake score=$score")
                        woke = true
                        break
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "wake loop failed", t)
                onError("موتور کلمه‌ی بیدارباش متوقف شد: ${t.message}")
            } finally {
                runCatching { record?.stop() }
                runCatching { record?.release() }
                running = false
                thread = null
            }
            if (woke) onWake()
        }, "jarvis-wake").apply { isDaemon = true; start() }
    }

    /** Releases the mic. Returns after the audio thread has let go of it. */
    fun stop() {
        running = false
        val t = thread
        if (t != null && t !== Thread.currentThread()) runCatching { t.join(1500) }
    }

    fun release() {
        stop()
        runCatching { detector?.close() }
        detector = null
    }

    companion object {
        private const val TAG = "JarvisWake"

        fun createDetector(context: Context): WakeWordDetector {
            fun asset(name: String) = context.assets.open("wake/$name").use { it.readBytes() }
            return WakeWordDetector(
                asset("melspectrogram.onnx"),
                asset("embedding_model.onnx"),
                asset("hey_jarvis_v0.1.onnx"),
                threads = 1,
            )
        }
    }
}
