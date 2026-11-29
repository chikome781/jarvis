package ai.jarvis.app.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * v3.1: FALLBACK only. The conversation records audio itself and lets the
 * server (Gemini) transcribe it — see AudioCapture. This class is used when
 * the user picks "Android recognizer" in Settings or the server STT fails.
 * It forces Persian (fa-IR) and Google's recognizer component, because on
 * Samsung the default recognizer ignored EXTRA_LANGUAGE and returned English.
 *
 * One-shot speech recognition as a suspend function (v3.0).
 *
 * Wraps Android's SpeechRecognizer (Google's recognizer on Samsung phones,
 * which needs internet for Persian). Always created and used on the main
 * thread, as the platform requires, and always destroyed afterwards so the
 * microphone is free for the wake-word engine.
 */
class Listener(private val context: Context) {

    sealed class Result {
        data class Text(val text: String) : Result()
        /** Nothing was said before the recognizer gave up (normal). */
        data object Silence : Result()
        data class Error(val code: Int, val message: String) : Result()
    }

    fun available(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    /**
     * Listens once. [onPartial] receives live partial text (for the overlay).
     * [silenceMs] is how long a pause ends the utterance.
     */
    suspend fun listenOnce(
        localeTag: String,
        silenceMs: Long = 1500,
        onReady: () -> Unit = {},
        onPartial: (String) -> Unit = {},
    ): Result = withContext<Result>(Dispatchers.Main) {
        if (!available()) return@withContext Result.Error(-1, "موتور تشخیص گفتار در دسترس نیست.")
        suspendCancellableCoroutine { cont ->
            val r = createRecognizer(context)
            var finished = false
            fun finish(res: Result) {
                if (finished) return
                finished = true
                runCatching { r.cancel() }
                runCatching { r.destroy() }
                if (cont.isActive) cont.resume(res)
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
                putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf(localeTag))
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, false)
                }
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            }
            var lastPartial = ""
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = onReady()
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onError(error: Int) {
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            finish(if (lastPartial.isNotBlank()) Result.Text(lastPartial) else Result.Silence)
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                            finish(Result.Error(error, "تشخیص گفتار به اینترنت نیاز دارد و اتصال برقرار نشد."))
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            finish(Result.Error(error, "اجازه‌ی میکروفون داده نشده است."))
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                            finish(Result.Error(error, "تشخیص گفتار مشغول است."))
                        else -> finish(Result.Error(error, "خطای تشخیص گفتار ($error)."))
                    }
                }

                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    finish(if (text.isNotEmpty()) Result.Text(text) else if (lastPartial.isNotBlank()) Result.Text(lastPartial) else Result.Silence)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.let { lastPartial = it; onPartial(it) }
                }
            })
            cont.invokeOnCancellation {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    finished = true
                    runCatching { r.cancel() }
                    runCatching { r.destroy() }
                }
            }
            r.startListening(intent)
        }
    }

    companion object {
        /** Google's recognizer (com.google.android.googlequicksearchbox), when installed. */
        val GOOGLE_RECOGNIZER = android.content.ComponentName(
            "com.google.android.googlequicksearchbox",
            "com.google.android.voicesearch.serviceapi.GoogleRecognitionService",
        )

        fun createRecognizer(context: Context): SpeechRecognizer {
            val hasGoogle = runCatching {
                context.packageManager.getServiceInfo(GOOGLE_RECOGNIZER, 0); true
            }.getOrDefault(false)
            return if (hasGoogle) SpeechRecognizer.createSpeechRecognizer(context, GOOGLE_RECOGNIZER)
            else SpeechRecognizer.createSpeechRecognizer(context)
        }
    }
}
