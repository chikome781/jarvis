package ai.jarvis.app.assist

import android.service.voice.VoiceInteractionService
import android.util.Log

/**
 * v3.1 — lets Jarvis be chosen as the phone's "Default digital assistant app"
 * (Settings → Apps → Default apps → Digital assistant app). Then the Samsung
 * side key (long press, when set to "Digital assistant"), the corner swipe
 * and the assistant gesture open [JarvisSession] — no always-on microphone
 * needed, exactly like Google Assistant / Gemini.
 *
 * Third-party apps cannot use the privileged HotwordDetectionService, so the
 * screen-off hotword stays optional ("Hey Jarvis" in Settings, with the green
 * mic dot while it is on).
 */
class JarvisInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        ready = true
        Log.i("JarvisAssist", "voice interaction service ready (Jarvis is the default assistant)")
    }

    override fun onShutdown() {
        ready = false
        super.onShutdown()
    }

    companion object {
        /** True while the system has Jarvis bound as the active assistant. */
        @Volatile var ready: Boolean = false
            private set
    }
}
