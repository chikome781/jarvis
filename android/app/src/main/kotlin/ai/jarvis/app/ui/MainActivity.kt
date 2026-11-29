package ai.jarvis.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.jarvis.app.JarvisApp
import ai.jarvis.app.conversation.VoiceAssistantService
import ai.jarvis.app.ui.theme.JarvisTheme
import kotlinx.coroutines.launch

/**
 * v3.1: AppCompatActivity so the per-app language (English default / Persian)
 * works on every Android version; edge-to-edge with real insets.
 */
class MainActivity : AppCompatActivity() {

    private var talkAfterGrant = false

    private val requestPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        SetupStatus.refresh(this)
        if (results[Manifest.permission.RECORD_AUDIO] == true) {
            if (talkAfterGrant) VoiceAssistantService.converseNow(this)
            else armIfEnabled()
        }
        talkAfterGrant = false
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun armIfEnabled() {
        val app = application as JarvisApp
        lifecycleScope.launch { if (app.settings.snapshot().wakeWord && hasMic()) VoiceAssistantService.arm(this@MainActivity) }
    }

    private fun talk() {
        if (hasMic()) VoiceAssistantService.converseNow(this)
        else {
            talkAfterGrant = true
            requestPermissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        }
    }

    private fun handleVoiceIntent(intent: Intent?) {
        val i = intent ?: return
        val wantsTalk = i.getBooleanExtra("start_conversation", false) ||
            i.getBooleanExtra("start_listening", false) ||
            i.action == Intent.ACTION_ASSIST ||
            i.action == Intent.ACTION_VOICE_COMMAND
        if (wantsTalk) {
            talk()
            // Tile: get out of the way so the user sees the phone, like Siri.
            if (i.getBooleanExtra("start_conversation", false)) moveTaskToBack(true)
        } else if (i.getBooleanExtra("arm_wake", false)) {
            armIfEnabled()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleVoiceIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        StatusOverlay.appVisible = true
    }

    override fun onStop() {
        StatusOverlay.appVisible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Every permission card is re-read whenever the user comes back from Settings.
        SetupStatus.refresh(this)
        armIfEnabled()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        UiLang.ensureDefault()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SetupStatus.watch(this)
        SetupStatus.refresh(this)
        if (savedInstanceState == null) handleVoiceIntent(intent)

        setContent {
            JarvisTheme {
                val vm: AgentViewModel = viewModel()
                val running by vm.running.collectAsStateWithLifecycle()
                val confirm by vm.pendingConfirm.collectAsStateWithLifecycle()
                val question by vm.pendingQuestion.collectAsStateWithLifecycle()

                JarvisApp(
                    running = running,
                    pendingConfirm = confirm,
                    pendingQuestion = question,
                    onSubmit = vm::submit,
                    onStop = vm::stop,
                    onMic = ::talk,
                    onEndVoice = { VoiceAssistantService.end(this) },
                    onConfirm = vm::answerConfirm,
                    onAnswer = vm::answerQuestion,
                    onClearTranscript = vm::clearTranscript,
                    onRequestPermissions = {
                        requestPermissions.launch(
                            arrayOf(
                                Manifest.permission.RECORD_AUDIO,
                                Manifest.permission.CALL_PHONE,
                                Manifest.permission.SEND_SMS,
                                Manifest.permission.READ_CONTACTS,
                                Manifest.permission.POST_NOTIFICATIONS,
                                Manifest.permission.READ_PHONE_STATE,
                                Manifest.permission.READ_CALL_LOG,
                                Manifest.permission.ANSWER_PHONE_CALLS,
                                Manifest.permission.CAMERA,
                                Manifest.permission.READ_CALENDAR,
                                Manifest.permission.WRITE_CALENDAR,
                                Manifest.permission.READ_MEDIA_AUDIO,
                                Manifest.permission.READ_MEDIA_IMAGES,
                                Manifest.permission.READ_MEDIA_VIDEO,
                            ),
                        )
                    },
                )
            }
        }
    }
}
