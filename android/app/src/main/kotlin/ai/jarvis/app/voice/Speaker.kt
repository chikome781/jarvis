package ai.jarvis.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import ai.jarvis.app.data.SettingsStore
import ai.jarvis.app.net.BridgeClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Speech output for the hands-free conversation (v3.0).
 *
 * Choice of engine, in order:
 *   1. Android TextToSpeech, when the phone has a Persian voice installed
 *      (Samsung's engine has none; Google's engine may, depending on version).
 *   2. Otherwise the relay's /api/tts (Gemini TTS) — natural Persian, needs
 *      internet, ~1-3 s latency per sentence.
 * The user can force either one in Settings ("auto" / "android" / "server").
 *
 * [speak] suspends until the audio has finished playing, so the conversation
 * can start listening only after Jarvis stops talking (no self-hearing).
 */
class Speaker(private val context: Context, private val bridge: BridgeClient) {

    private var tts: TextToSpeech? = null
    private val ttsReady = CompletableDeferred<Boolean>()
    private var player: MediaPlayer? = null
    private var pendingTts: CompletableDeferred<Unit>? = null

    /** What was decided for this phone, for the Settings screen. */
    @Volatile var lastEngine: String = "?"
        private set

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady.complete(status == TextToSpeech.SUCCESS)
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { pendingTts?.complete(Unit) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { pendingTts?.complete(Unit) }
            override fun onError(utteranceId: String?, errorCode: Int) { pendingTts?.complete(Unit) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { pendingTts?.complete(Unit) }
        })
    }

    /** True when Android's own TTS can speak [localeTag] offline/locally. */
    suspend fun androidVoiceAvailable(localeTag: String): Boolean {
        val ok = withTimeoutOrNull(4000) { ttsReady.await() } ?: false
        if (!ok) return false
        val engine = tts ?: return false
        val locale = Locale.forLanguageTag(localeTag)
        val avail = runCatching { engine.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (avail < TextToSpeech.LANG_AVAILABLE) return false
        // A voice that is listed but not downloaded says "notInstalled".
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        val match = voices.filter { it.locale.language == locale.language }
        if (voices.isNotEmpty() && match.isEmpty()) return false
        return match.isEmpty() || match.any { !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
    }

    /** Speaks [text] and returns when it has finished (or failed). */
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
            // Last resort: whatever voice the phone has. Better than silence;
            // the overlay still shows the text.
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
        withContext(Dispatchers.Main) {
            engine.language = Locale.forLanguageTag(localeTag)
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
        }
        // Never hang the conversation on a lost callback.
        withTimeoutOrNull(60_000L + text.length * 150L) { done.await() }
    }

    /**
     * Server speech, sentence-chunked so a long answer starts playing after
     * the first sentence; the next chunk is fetched while the current plays.
     */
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

    /** Plays a bundled raw resource (the instant «بله عرفان!» greeting). */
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
                mp.setOnPreparedListener { it.start() }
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
        runCatching { mp.stop() }
        runCatching { mp.release() }
        if (player === mp) player = null
    }

    private fun stopPlayer() { player?.let { release(it) } }

    /** Stops whatever is being said right now. */
    fun stop() {
        runCatching { tts?.stop() }
        pendingTts?.complete(Unit)
        val p = player
        if (p != null) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { release(p) }
        }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
    }

    companion object {
        private const val TAG = "JarvisSpeaker"

        /** Splits at sentence ends so each request stays under [max] chars. */
        fun chunk(text: String, max: Int): List<String> {
            if (text.length <= max) return listOf(text)
            val parts = text.split(Regex("(?<=[.!؟?。\\n])\\s+")).filter { it.isNotBlank() }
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
