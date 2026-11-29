package ai.jarvis.app.assist

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import ai.jarvis.app.JarvisApp
import ai.jarvis.app.voice.AudioCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * v3.1 — the recognition service Android requires of a digital-assistant app.
 * It is a real one: it records with the same end-pointer as the conversation
 * and transcribes on the user's own server (Gemini, Persian-first), so voice
 * typing that goes through the "default voice recognizer" also understands
 * Persian. Jarvis's own fallback path never routes here (it asks for Google's
 * recognizer explicitly).
 */
class JarvisRecognitionService : RecognitionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        val cb = listener ?: return
        job?.cancel()
        job = scope.launch {
            runCatching { cb.readyForSpeech(Bundle()) }
            val r = AudioCapture.recordUtterance(
                startTimeoutMs = 6_000, endSilenceMs = 900, maxMs = 30_000,
                onSpeechStart = { scope.launch { runCatching { cb.beginningOfSpeech() } } },
            )
            when (r) {
                is AudioCapture.Result.NoSpeech -> runCatching { cb.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }
                is AudioCapture.Result.Error -> runCatching { cb.error(SpeechRecognizer.ERROR_AUDIO) }
                is AudioCapture.Result.Audio -> {
                    runCatching { cb.endOfSpeech() }
                    val text = runCatching { (application as JarvisApp).bridge.stt(r.wav).transcript }
                    text.fold(
                        onSuccess = { t ->
                            if (t.isBlank()) runCatching { cb.error(SpeechRecognizer.ERROR_NO_MATCH) }
                            else runCatching {
                                cb.results(Bundle().apply {
                                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(t))
                                    putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(0.9f))
                                })
                            }
                        },
                        onFailure = { runCatching { cb.error(SpeechRecognizer.ERROR_NETWORK) } },
                    )
                }
            }
        }
    }

    override fun onStopListening(listener: Callback?) { /* the end-pointer decides */ }

    override fun onCancel(listener: Callback?) { job?.cancel() }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
