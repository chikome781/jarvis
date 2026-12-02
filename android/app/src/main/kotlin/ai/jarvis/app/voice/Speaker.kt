package ai.jarvis.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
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
            speakAndroid(clean, snap.locale)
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
            speakAndroid(clean, snap.locale)
        }
    }

    private suspend fun speakAndroid(text: String, localeTag: String) {
        val ok = withTimeoutOrNull(4000) { ttsReady.await() } ?: false
        val engine = tts
        if (!ok || engine == null) return
        val done = CompletableDeferred<Unit>()
        pendingTts = done
        lastRangePulseAt = 0L
        rangeLevel = 0f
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
            playFile(f)
        }
        true
    }

    suspend fun playRaw(resId: Int) {
        val afd = context.resources.openRawResourceFd(resId) ?: return
        play { mp -> mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length); afd.close() }
    }

    private suspend fun playFile(f: File) = play { mp -> mp.setDataSource(f.absolutePath) }

    private suspend fun play(setSource: (MediaPlayer) -> Unit) = withContext(Dispatchers.Main) {
        stopPlayer()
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
                setSource(mp)
                mp.setOnCompletionListener { if (cont.isActive) cont.resume(Unit); release(mp) }
                mp.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(Unit); release(mp); true }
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
                if (cont.isActive) cont.resume(Unit)
            }
            cont.invokeOnCancellation { release(mp) }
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

    companion object {
        private const val TAG = "JarvisSpeaker"

        fun chunk(text: String, max: Int): List<String> {
            if (text.length <= max) return listOf(text)
            val parts = text.split(Regex("(?<=[.!؟?。\n])\s+")).filter { it.isNotBlank() }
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
