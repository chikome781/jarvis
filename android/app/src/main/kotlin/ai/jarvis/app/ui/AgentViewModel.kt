package ai.jarvis.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.jarvis.app.JarvisApp
import ai.jarvis.app.access.AccessibilityBridge
import ai.jarvis.app.exec.AppResolver
import ai.jarvis.app.exec.CommsActions
import ai.jarvis.app.exec.DeviceActions
import ai.jarvis.app.exec.Executor
import ai.jarvis.app.exec.FileActions
import ai.jarvis.app.exec.MediaActions
import ai.jarvis.app.exec.ScreenController
import ai.jarvis.app.exec.SocialActions
import ai.jarvis.app.net.HealthResult
import ai.jarvis.app.conversation.StepLabels
import ai.jarvis.app.conversation.VoiceSession
import ai.jarvis.core.ConverseRequest
import ai.jarvis.core.AgentLoop
import ai.jarvis.core.Device
import ai.jarvis.core.RunResult
import ai.jarvis.core.Step
import ai.jarvis.core.StepOutcome
import ai.jarvis.core.StopReason
import ai.jarvis.core.TaskNote
import ai.jarvis.core.Turn
import ai.jarvis.core.Ui
import ai.jarvis.core.voice.TurnSpeech
import ai.jarvis.core.voice.VoiceIntents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The ViewModel that wires the pure-Kotlin agent loop to the real device.
 *
 * It owns:
 *   - the conversation transcript shown in the UI
 *   - the confirmation dialog queue (the loop suspends until the user answers)
 *   - the ask_user dialog queue
 *   - the running job, so the user can stop it
 */
class AgentViewModel(app: Application) : AndroidViewModel(app) {

    private val jarvis = app as JarvisApp
    private val settings = jarvis.settings
    private val bridge = jarvis.bridge

    private val speaker by lazy { ai.jarvis.app.voice.Speaker(app, bridge) }

    private val deviceActions = DeviceActions(app)
    private val comms = CommsActions(app)
    private val media = MediaActions(app, settings)
    private val files = FileActions(app)
    private val social = SocialActions(app)
    private val apps = AppResolver(app)

    private val screen = ScreenController(
        bridgeProvider = { AccessibilityBridge.instance },
        screenshotProvider = {
            ai.jarvis.app.access.AccessibilityBridge.instance?.captureBlocking() ?: ScreenCaptureHolder.latest()
        },
    )

    private val executor = Executor(app, screen, deviceActions, comms, media, files, social, apps)

    // ------------------------------------------------------------------ state

    data class PendingConfirm(val step: Step, val deferred: CompletableDeferred<Boolean>)
    data class PendingQuestion(val question: String, val options: List<String>, val secret: Boolean, val deferred: CompletableDeferred<String?>)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _pendingConfirm = MutableStateFlow<PendingConfirm?>(null)
    val pendingConfirm: StateFlow<PendingConfirm?> = _pendingConfirm.asStateFlow()

    private val _pendingQuestion = MutableStateFlow<PendingQuestion?>(null)
    val pendingQuestion: StateFlow<PendingQuestion?> = _pendingQuestion.asStateFlow()

    private val _health = MutableStateFlow<HealthResult?>(null)
    val health: StateFlow<HealthResult?> = _health.asStateFlow()

    private var job: Job? = null
    private var lastFa = true
    private var lastSubmittedTask = ""
    private var lastSubmittedDoneAt = 0L

    // ------------------------------------------------------------------- loop

    private val device = object : Device {
        override suspend fun execute(step: Step): StepOutcome = executor.execute(step)
        override suspend fun deviceState() = executor.deviceState()
        override suspend fun initialSnapshot(): StepOutcome = executor.initialSnapshot()
        override suspend fun observeWithVision(): StepOutcome = executor.observeWithVision()
        override fun needsConfirmation(step: Step): Boolean = executor.needsConfirmation(step)
        override suspend fun confirm(step: Step): Boolean {
            val deferred = CompletableDeferred<Boolean>()
            _pendingConfirm.value = PendingConfirm(step, deferred)
            return deferred.await()
        }
    }

    private val ui = object : Ui {
        override suspend fun say(text: String) {
            VoiceSession.set(VoiceSession.Phase.ACTING, text)
        }

        override suspend fun askUser(question: String, options: List<String>, secret: Boolean): String? {
            val deferred = CompletableDeferred<String?>()
            _pendingQuestion.value = PendingQuestion(question, options, secret, deferred)
            return deferred.await()
        }

        override suspend fun onStep(step: Step, outcome: StepOutcome) {
            val label = StepLabels.describe(step)
            VoiceSession.set(VoiceSession.Phase.ACTING, label)
            if (!outcome.ok) VoiceSession.add(VoiceSession.Kind.ERROR, "$label — ${outcome.error ?: "failed"}")
        }
    }

    /**
     * v3.1: a typed message is one conversation turn, like a spoken one —
     * chat answers come back as text; phone tasks run the agent loop.
     */
    fun submit(utterance: String) {
        val text = utterance.trim()
        if (text.isBlank() || _running.value) return
        lastFa = Regex("[\u0600-\u06FF]").containsMatchIn(text)
        if (VoiceIntents.isWakeName(text)) {
            VoiceSession.add(VoiceSession.Kind.USER, text)
            val dec = TurnSpeech.decide(null, lastLine = VoiceSession.lastAssistantLine(), userText = text, persian = lastFa)
            if (dec.speak) {
                VoiceSession.add(VoiceSession.Kind.JARVIS, dec.text)
                remember("assistant", dec.text)
            }
            return
        }
        val normText = VoiceIntents.normalize(text)
        if (VoiceSession.isDuplicateTask(text) || (normText == lastSubmittedTask && System.currentTimeMillis() - lastSubmittedDoneAt < 5_000L)) return
        VoiceSession.add(VoiceSession.Kind.USER, text)
        _running.value = true

        job = viewModelScope.launch {
            try {
                val snap = settings.snapshot()
                VoiceSession.set(VoiceSession.Phase.THINKING)
                val resp = try {
                    bridge.converse(ConverseRequest(text, VoiceSession.recentTurns(6), snap.locale, snap.userName, sessionState = VoiceSession.sessionState()))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    VoiceSession.add(VoiceSession.Kind.ERROR, e.message ?: "Server unreachable")
                    return@launch
                }
                remember("user", text)
                if (!resp.isTask) {
                    val dec = TurnSpeech.decide(resp, lastLine = VoiceSession.lastAssistantLine(), userText = text, persian = lastFa)
                    if (dec.speak) {
                        VoiceSession.add(VoiceSession.Kind.JARVIS, dec.text)
                        remember("assistant", dec.text)
                        if (snap.speakReplies) speakQuietly(dec.text)
                    }
                    return@launch
                }
                VoiceSession.beginTask(resp.taskGoal)
                VoiceSession.add(VoiceSession.Kind.STEP, resp.taskGoal)
                VoiceSession.set(VoiceSession.Phase.ACTING)
                val loop = AgentLoop(planner = bridge, device = device, ui = ui, maxIterations = snap.maxIterations)
                val result = try {
                    loop.run(resp.taskGoal, VoiceSession.recentTurns(6), snap.locale)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    val lastStep = loop.stepLog.lastOrNull()?.step?.let { TaskNote.label(it) }
                    VoiceSession.recordTaskOutcome(resp.taskGoal, StopReason.CANCELLED, lastStep)
                    remember("assistant", TaskNote.format(resp.taskGoal, loop.stepLog, null))
                    throw e
                }
                val lastStep = result.outcomes.lastOrNull()?.step?.let { TaskNote.label(it) }
                VoiceSession.recordTaskOutcome(resp.taskGoal, result.reason, lastStep)
                if (result.reason == StopReason.DONE) {
                    lastSubmittedTask = normText
                    lastSubmittedDoneAt = System.currentTimeMillis()
                }
                val dec = TurnSpeech.decide(resp, result, lastLine = VoiceSession.lastAssistantLine(), userText = text, persian = lastFa)
                if (dec.speak) {
                    VoiceSession.add(if (dec.error) VoiceSession.Kind.ERROR else VoiceSession.Kind.JARVIS, dec.text)
                    if (snap.speakReplies) speakQuietly(dec.text)
                }
                val prefix = if (dec.speak) dec.text + "\n" else ""
                remember("assistant", prefix + TaskNote.format(resp.taskGoal, result))
            } finally {
                _running.value = false
                if (VoiceSession.state.value.phase == VoiceSession.Phase.THINKING || VoiceSession.state.value.phase == VoiceSession.Phase.ACTING) {
                    VoiceSession.set(VoiceSession.Phase.OFF)
                }
            }
        }
    }

    /** v3.3: the shared, persistent history (also written by the voice service). */
    private fun remember(role: String, content: String) {
        if (content.isBlank()) return
        VoiceSession.remember(role, content)
    }

    private suspend fun speakQuietly(text: String) {
        runCatching { speaker.speak(text, settings.snapshot()) }
    }

    fun stop() {
        job?.cancel()
        job = null
        _running.value = false
        _pendingConfirm.value?.deferred?.complete(false)
        _pendingConfirm.value = null
        _pendingQuestion.value?.deferred?.complete(null)
        _pendingQuestion.value = null
        speaker.stop()
        VoiceSession.set(VoiceSession.Phase.OFF)
    }

    fun answerConfirm(approved: Boolean) {
        _pendingConfirm.value?.deferred?.complete(approved)
        _pendingConfirm.value = null
    }

    fun answerQuestion(answer: String?) {
        _pendingQuestion.value?.deferred?.complete(answer)
        _pendingQuestion.value = null
    }

    // ----------------------------------------------------------------- health

    fun testConnection() {
        viewModelScope.launch {
            _health.value = null
            _health.value = bridge.health()
        }
    }

    fun clearHealth() { _health.value = null }

    // ---------------------------------------------------------------- helpers

    fun clearTranscript() {
        VoiceSession.clearLines()
    }

    override fun onCleared() {
        super.onCleared()
        speaker.shutdown()
    }
}
