package ai.jarvis.app.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
import ai.jarvis.app.conversation.VoiceSession
import ai.jarvis.app.data.SettingsStore
import ai.jarvis.app.net.BridgeClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class Speaker(private val context: Context, private val bridge: BridgeClient) {

    private var tts: TextToSpeech? = null
    private val ttsReady = CompletableDeferred<Boolean>()
    private var player: MediaPlayer? = null
    private var visualizer: Visualizer? = null
    private var lipJob: Job? = null
    private var pendingTts: CompletableDeferred<Unit>? = null
    private val lipScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var lastRangePulseAt = 0L
    @Volatile private var rangeLevel = 0f

    @Volatile var lastEngine: String = "?"
        private set

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady.complete(status == TextToSpeech.SUCCESS)
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                lastRangePulseAt = SystemClock.elapsedRealtime()
                val wordLen = (end - start).coerceIn(1, 10)
                rangeLevel = (0.48f + wordLen * 0.05f).coerceAtMost(0.95f)
                VoiceSession.setSpeechLevel(rangeLevel)
            }
            override fun onDone(utteranceId: String?) {
                VoiceSession.setSpeechLevel(0f)
                pendingTts?.complete(Unit)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                VoiceSession.setSpeechLevel(0f)
                pendingTts?.complete(Unit)
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                VoiceSession.setSpeechLevel(0f)
                pendingTts?.complete(Unit)
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                VoiceSession.setSpeechLevel(0f)
                pendingTts?.complete(Unit)
            }
        })
    }

    suspend fun androidVoiceAvailable(localeTag: String): Boolean {
        val ok = withTimeoutOrNull(4000) { ttsReady.await() } ?: false
        if (!ok) return false
        val engine = tts ?: return false
        val locale = Locale.forLanguageTag(localeTag)
        val avail = runCatching { engine.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (avail < TextToSpeech.LANG_AVAILABLE) return false
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        val match = voices.filter { it.locale.language == locale.language }
        if (voices.isNotEmpty() && match.isEmpty()) return false
        return match.isEmpty() || match.any { !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
    }

    suspend fun speak(text: String, snap: SettingsStore.Snapshot) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val useAndroid = when (snap.voiceMode) {
            "android" -> true
            "server" -> false
            else -> androidVoiceAvailable(snap.locale)
        }
        if (useAndroid) {
            lastEngine = "android"
            speakAndroid(clean, snap.locale, snap)
            return
        }
        lastEngine = "server"
        val ok = try {
            speakServer(clean, snap)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "server TTS failed: ${e.message}")
            false
        }
        if (!ok) {
            lastEngine = "android-fallback"
            speakAndroid(clean, snap.locale, snap)
        }
    }

    private suspend fun speakAndroid(text: String, localeTag: String, snap: SettingsStore.Snapshot) {
        val ok = withTimeoutOrNull(4000) { ttsReady.await() } ?: false
        val engine = tts
        if (!ok || engine == null) return
        val done = CompletableDeferred<Unit>()
        pendingTts = done
        lastRangePulseAt = 0L
        rangeLevel = 0f
        val bargeInCleanup = startBargeInMonitor(snap)
        val tracker = lipScope.launch {
            val t0 = SystemClock.elapsedRealtime()
            while (isActive && !done.isCompleted) {
                val now = SystemClock.elapsedRealtime()
                val level = if (now - lastRangePulseAt < 280L) {
                    val decay = 1f - ((now - lastRangePulseAt) / 280f)
                    (rangeLevel * (0.35f + 0.65f * decay)).coerceIn(0f, 1f)
                } else {
                    val s = (now - t0) / 1000.0
                    val syllable = abs(sin(s * 11.5)) * 0.62 + abs(sin(s * 4.7)) * 0.25
                    (0.18 + syllable * 0.72).toFloat().coerceIn(0f, 0.9f)
                }
                VoiceSession.setSpeechLevel(level)
                delay(45)
            }
        }
        try {
            withContext(Dispatchers.Main) {
                engine.language = Locale.forLanguageTag(localeTag)
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
            }
            withTimeoutOrNull(60_000L + text.length * 150L) { done.await() }
        } finally {
            tracker.cancel()
            bargeInCleanup?.invoke()
            VoiceSession.setSpeechLevel(0f)
        }
    }

    private suspend fun speakServer(text: String, snap: SettingsStore.Snapshot): Boolean = coroutineScope {
        val chunks = chunk(text, 600)
        var next = async(Dispatchers.IO) { bridge.tts(chunks[0], snap.ttsVoice, snap.locale) }
        for (i in chunks.indices) {
            val audio = next.await()
            if (i + 1 < chunks.size) {
                val t = chunks[i + 1]
                next = async(Dispatchers.IO) { bridge.tts(t, snap.ttsVoice, snap.locale) }
            }
            val f = File(context.cacheDir, "tts_$i.wav")
            withContext(Dispatchers.IO) { f.writeBytes(audio) }
            playFile(f, snap)
        }
        true
    }

    suspend fun playRaw(resId: Int, snap: SettingsStore.Snapshot) {
        val afd = context.resources.openRawResourceFd(resId) ?: return
        val path = "raw://$resId" // placeholder, we'll use the file descriptor approach
        playRawFd(afd, snap)
    }

    private suspend fun playRawFd(afd: android.content.res.AssetFileDescriptor, snap: SettingsStore.Snapshot) = withContext(Dispatchers.Main) {
        stopPlayer()
        val bargeInCleanup = startBargeInMonitor(snap)
        suspendCancellableCoroutine { cont ->
            val mp = MediaPlayer()
            player = mp
            var lastVisMs = 0L
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                mp.setOnCompletionListener { if (cont.isActive) cont.resume(Unit); release(mp); bargeInCleanup?.invoke() }
                mp.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(Unit); release(mp); bargeInCleanup?.invoke(); true }
                mp.setOnPreparedListener { ready ->
                    ready.start()
                    runCatching {
                        val size = Visualizer.getCaptureSizeRange()[0].coerceIn(128, 512)
                        visualizer = Visualizer(ready.audioSessionId).apply {
                            captureSize = size
                            setDataCaptureListener(
                                object : Visualizer.OnDataCaptureListener {
                                    override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                                        if (waveform == null || waveform.isEmpty()) return
                                        var sumSq = 0.0
                                        for (b in waveform) {
                                            val s = ((b.toInt() and 0xFF) - 128) / 128.0
                                            sumSq += s * s
                                        }
                                        val rms = sqrt(sumSq / waveform.size).toFloat()
                                        val level = ((rms - 0.018f) * 4.5f).coerceIn(0f, 1f)
                                        if (level > 0.02f) lastVisMs = SystemClock.elapsedRealtime()
                                        VoiceSession.setSpeechLevel(level)
                                    }
                                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {}
                                },
                                (Visualizer.getMaxCaptureRate() / 2).coerceAtLeast(10_000),
                                true,
                                false,
                            )
                            enabled = true
                        }
                    }
                    lipJob?.cancel()
                    lipJob = lipScope.launch {
                        val t0 = SystemClock.elapsedRealtime()
                        delay(160)
                        while (isActive && player === ready) {
                            val playing = runCatching { ready.isPlaying }.getOrDefault(false)
                            if (playing && SystemClock.elapsedRealtime() - lastVisMs > 220L) {
                                val s = (SystemClock.elapsedRealtime() - t0) / 1000.0
                                val cad = abs(sin(s * 12.2)) * 0.65 + abs(sin(s * 5.3)) * 0.25
                                VoiceSession.setSpeechLevel((0.16 + cad * 0.72).toFloat().coerceIn(0f, 0.9f))
                            }
                            delay(45)
                        }
                    }
                }
                mp.prepareAsync()
            } catch (e: Exception) {
                Log.w(TAG, "playRaw failed: ${e.message}")
                release(mp)
                bargeInCleanup?.invoke()
                if (cont.isActive) cont.resume(Unit)
            }
            cont.invokeOnCancellation { release(mp); bargeInCleanup?.invoke() }
        }
    }

    private suspend fun playFile(f: File, snap: SettingsStore.Snapshot) = play(f.absolutePath, snap)

    private suspend fun play(path: String, snap: SettingsStore.Snapshot) = withContext(Dispatchers.Main) {
        stopPlayer()
        val bargeInCleanup = startBargeInMonitor(snap)
        suspendCancellableCoroutine { cont ->
            val mp = MediaPlayer()
            player = mp
            var lastVisMs = 0L
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(path)
                mp.setOnCompletionListener { if (cont.isActive) cont.resume(Unit); release(mp); bargeInCleanup?.invoke() }
                mp.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(Unit); release(mp); bargeInCleanup?.invoke(); true }
                mp.setOnPreparedListener { ready ->
                    ready.start()
                    runCatching {
                        val size = Visualizer.getCaptureSizeRange()[0].coerceIn(128, 512)
                        visualizer = Visualizer(ready.audioSessionId).apply {
                            captureSize = size
                            setDataCaptureListener(
                                object : Visualizer.OnDataCaptureListener {
                                    override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                                        if (waveform == null || waveform.isEmpty()) return
                                        var sumSq = 0.0
                                        for (b in waveform) {
                                            val s = ((b.toInt() and 0xFF) - 128) / 128.0
                                            sumSq += s * s
                                        }
                                        val rms = sqrt(sumSq / waveform.size).toFloat()
                                        val level = ((rms - 0.018f) * 4.5f).coerceIn(0f, 1f)
                                        if (level > 0.02f) lastVisMs = SystemClock.elapsedRealtime()
                                        VoiceSession.setSpeechLevel(level)
                                    }
                                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {}
                                },
                                (Visualizer.getMaxCaptureRate() / 2).coerceAtLeast(10_000),
                                true,
                                false,
                            )
                            enabled = true
                        }
                    }
                    lipJob?.cancel()
                    lipJob = lipScope.launch {
                        val t0 = SystemClock.elapsedRealtime()
                        delay(160)
                        while (isActive && player === ready) {
                            val playing = runCatching { ready.isPlaying }.getOrDefault(false)
                            if (playing && SystemClock.elapsedRealtime() - lastVisMs > 220L) {
                                val s = (SystemClock.elapsedRealtime() - t0) / 1000.0
                                val cad = abs(sin(s * 12.2)) * 0.65 + abs(sin(s * 5.3)) * 0.25
                                VoiceSession.setSpeechLevel((0.16 + cad * 0.72).toFloat().coerceIn(0f, 0.9f))
                            }
                            delay(45)
                        }
                    }
                }
                mp.prepareAsync()
            } catch (e: Exception) {
                Log.w(TAG, "play failed: ${e.message}")
                release(mp)
                bargeInCleanup?.invoke()
                if (cont.isActive) cont.resume(Unit)
            }
            cont.invokeOnCancellation { release(mp); bargeInCleanup?.invoke() }
        }
    }

    private fun release(mp: MediaPlayer) {
        lipJob?.cancel()
        lipJob = null
        runCatching { visualizer?.enabled = false }
        runCatching { visualizer?.release() }
        visualizer = null
        VoiceSession.setSpeechLevel(0f)
        runCatching { mp.stop() }
        runCatching { mp.release() }
        if (player === mp) player = null
    }

    private fun stopPlayer() { player?.let { release(it) } }

    fun stop() {
        runCatching { tts?.stop() }
        pendingTts?.complete(Unit)
        lipJob?.cancel()
        VoiceSession.setSpeechLevel(0f)
        val p = player
        if (p != null) {
            Handler(Looper.getMainLooper()).post { release(p) }
        }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
    }

    /** Starts barge-in monitoring if enabled in settings. Returns a cleanup function. */
    private fun startBargeInMonitor(snap: SettingsStore.Snapshot): (() -> Unit)? {
        if (!snap.bargeInEnabled) return null
        val monitor = BargeInMonitor(context, this)
        monitor.start()
        return { monitor.stop() }
    }

    companion object {
        private const val TAG = "JarvisSpeaker"

        fun chunk(text: String, max: Int): List<String> {
            if (text.length <= max) return listOf(text)
            val parts = text.split(Regex("(?<=[.!?؟。])\\s+")).filter { it.isNotBlank() }
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            for (p in parts) {
                if (cur.length + p.length + 1 > max && cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                if (p.length > max) { p.chunked(max).forEach { out += it } } else { if (cur.isNotEmpty()) cur.append(' '); cur.append(p) }
            }
            if (cur.isNotEmpty()) out += cur.toString()
            return out.ifEmpty { listOf(text.take(max)) }
        }
    }
}

/**
 * Monitors microphone for user speech while TTS is playing (barge-in).
 * Uses AudioRecord with AcousticEchoCanceler to suppress TTS playback echo.
 * When user speech is detected above the calibrated threshold, calls speaker.stop().
 */
private class BargeInMonitor(
    private val context: Context,
    private val speaker: Speaker,
) {
    private var record: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var monitorJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val frameSize = 512 // 32ms at 16kHz
    private var noiseFloor = 0.0
    private var calibFrames = 0
    private val calibMaxFrames = 20 // ~640ms calibration
    private val bargeInThreshold = 0.02 // RMS threshold above noise floor

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // Barge-in is best-effort; without mic permission we simply skip it
            // instead of crashing (permission is already required elsewhere for
            // normal listening, but it can be revoked mid-session on some OEMs).
            return
        }
        val minBuf = AudioRecord.getMinBufferSize(
            16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, frameSize * 4)
        @Suppress("MissingPermission") // checked above
        record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, // enables AEC on supported devices
            16_000,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
        if (record?.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            record = null
            return
        }
        // Explicitly enable AcousticEchoCanceler as backup
        if (AcousticEchoCanceler.isAvailable()) {
            aec = AcousticEchoCanceler.create(record!!.audioSessionId)
            aec?.enabled = true
        }
        record?.startRecording()
        noiseFloor = 0.0
        calibFrames = 0
        monitorJob = scope.launch {
            val frame = ShortArray(frameSize)
            var frameCount = 0
            while (isActive) {
                val read = record?.read(frame, 0, frameSize) ?: break
                if (read < 0) break
                val rms = calculateRms(frame, read)
                // Calibration phase: learn noise floor (TTS playback residual)
                if (calibFrames < calibMaxFrames) {
                    noiseFloor = if (calibFrames == 0) rms else min(noiseFloor, rms * 1.1)
                    calibFrames++
                } else {
                    // Detect user speech: RMS significantly above noise floor
                    val threshold = max(noiseFloor * 3.0, bargeInThreshold)
                    if (rms > threshold) {
                        // User speech detected - stop TTS
                        scope.launch(Dispatchers.Main) { speaker.stop() }
                        break
                    }
                    // Slowly track rising noise floor
                    noiseFloor = min(noiseFloor * 0.995 + rms * 0.005, max(noiseFloor, rms))
                }
                // Yield periodically (every ~10 frames, independent of calibration state)
                frameCount++
                if (frameCount % 10 == 0) kotlinx.coroutines.yield()
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
        runCatching { aec?.enabled = false }
        runCatching { aec?.release() }
        aec = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
    }

    private fun calculateRms(frame: ShortArray, length: Int): Double {
        if (length <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until length) {
            val v = frame[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / length)
    }
}
