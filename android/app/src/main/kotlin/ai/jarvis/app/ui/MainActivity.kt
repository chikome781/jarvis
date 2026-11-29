package ai.jarvis.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.jarvis.app.ui.theme.JarvisTheme

class MainActivity : ComponentActivity() {

    private val requestPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        // v3.0: once the microphone is allowed, arm "Hey Jarvis".
        if (results[android.Manifest.permission.RECORD_AUDIO] == true) armVoice()
    }

    private fun armVoice() {
        ai.jarvis.app.conversation.VoiceAssistantService.arm(this)
    }

    private fun handleVoiceIntent(intent: android.content.Intent?) {
        val i = intent ?: return
        val wantsTalk = i.getBooleanExtra("start_conversation", false) ||
            i.getBooleanExtra("start_listening", false) ||
            i.action == android.content.Intent.ACTION_ASSIST ||
            i.action == android.content.Intent.ACTION_VOICE_COMMAND
        if (wantsTalk) {
            ai.jarvis.app.conversation.VoiceAssistantService.converseNow(this)
            // Get out of the way so the user sees the phone, like Siri.
            if (i.getBooleanExtra("start_conversation", false)) moveTaskToBack(true)
        } else if (i.getBooleanExtra("arm_wake", false)) {
            armVoice()
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleVoiceIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Arming from the foreground is what Android allows for a mic service.
        val app = application as ai.jarvis.app.JarvisApp
        lifecycleScope.launch {
            if (app.settings.snapshot().wakeWord) armVoice()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleVoiceIntent(intent)

        setContent {
            JarvisTheme {
                val vm: AgentViewModel = viewModel()
                val state by vm.messages.collectAsStateWithLifecycle()
                val running by vm.running.collectAsStateWithLifecycle()
                val confirm by vm.pendingConfirm.collectAsStateWithLifecycle()
                val question by vm.pendingQuestion.collectAsStateWithLifecycle()
                val health by vm.health.collectAsStateWithLifecycle()

                JarvisApp(
                    messages = state,
                    running = running,
                    pendingConfirm = confirm,
                    pendingQuestion = question,
                    health = health,
                    voice = vm.voice,
                    onSubmit = vm::submit,
                    onStop = vm::stop,
                    onListen = vm::startListening,
                    onStopListening = vm::stopListening,
                    onConfirm = vm::answerConfirm,
                    onAnswer = vm::answerQuestion,
                    onTestConnection = vm::testConnection,
                    onClearHealth = vm::clearHealth,
                    onClearTranscript = vm::clearTranscript,
                    onRequestPermissions = {
                        requestPermissions.launch(
                            arrayOf(
                                android.Manifest.permission.RECORD_AUDIO,
                                android.Manifest.permission.CALL_PHONE,
                                android.Manifest.permission.SEND_SMS,
                                android.Manifest.permission.READ_CONTACTS,
                                android.Manifest.permission.POST_NOTIFICATIONS,
                                android.Manifest.permission.READ_PHONE_STATE,
                                android.Manifest.permission.READ_CALL_LOG,
                                android.Manifest.permission.ANSWER_PHONE_CALLS,
                                android.Manifest.permission.CAMERA,
                                android.Manifest.permission.READ_CALENDAR,
                                android.Manifest.permission.WRITE_CALENDAR,
                                android.Manifest.permission.READ_MEDIA_AUDIO,
                                android.Manifest.permission.READ_MEDIA_IMAGES,
                                android.Manifest.permission.READ_MEDIA_VIDEO,
                            ),
                        )
                    },
                )
            }
        }
    }
}
