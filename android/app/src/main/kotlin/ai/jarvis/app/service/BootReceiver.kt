package ai.jarvis.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch

/**
 * Re-arms the quick-settings tile after a reboot.
 *
 * v3.0: also tries to re-arm the wake word, which the user turned on in Settings.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        // v3.0: try to re-arm "Hey Jarvis". Android 14+ may refuse a
        // microphone service started from boot; then opening the app once
        // (or the accessibility service connecting) arms it.
        // v3.1: only when the user turned "Hey Jarvis" on (it is off by default).
        context?.let { ctx ->
            val pending = goAsync()
            val app = ctx.applicationContext as ai.jarvis.app.JarvisApp
            app.appScope.launch {
                try {
                    if (app.settings.snapshot().wakeWord) {
                        if (android.os.Build.VERSION.SDK_INT >= 34) {
                            ai.jarvis.app.conversation.VoiceAssistantService.remindToArm(ctx)
                        } else {
                            ai.jarvis.app.conversation.VoiceAssistantService.arm(ctx)
                        }
                    }
                } finally {
                    pending.finish()
                }
            }
        }
        // Requesting the tile update re-registers it with SystemUI.
        runCatching {
            android.service.quicksettings.TileService.requestListeningState(
                context!!,
                android.content.ComponentName(context, JarvisTileService::class.java),
            )
        }
    }
}
