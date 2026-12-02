package ai.jarvis.app.conversation

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import ai.jarvis.app.JarvisApp
import ai.jarvis.app.R
import ai.jarvis.app.data.SettingsStore
import ai.jarvis.app.ui.MainActivity
import ai.jarvis.app.ui.StatusOverlay
import ai.jarvis.app.voice.AudioCapture
import ai.jarvis.app.voice.Listener
import ai.jarvis.app.voice.Speaker
import ai.jarvis.app.voice.WakeWordEngine
import ai.jarvis.core.voice.WakeProfile
import ai.jarvis.core.AgentLoop
import ai.jarvis.core.ConverseRequest
import ai.jarvis.core.ConverseResponse
import ai.jarvis.core.Device
import ai.jarvis.core.RunResult
import ai.jarvis.core.Step
import ai.jarvis.core.StepOutcome
import ai.jarvis.core.StopReason
import ai.jarvis.core.TaskNote
import ai.jarvis.core.Ui
import ai.jarvis.core.voice.TurnPolicy
import ai.jarvis.core.voice.TurnSpeech
import ai.jarvis.core.voice.UtteranceGate
import ai.jarvis.core.voice.VoiceIntents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Jarvis v3.1 — the conversation engine.
 *
 * v3.1 changes: speech is recorded in-app (AudioCapture, silence
 * end-pointing) and sent to the server, which transcribes it with Gemini
 * (Persian-first) and answers in the same call. Android's recognizer is only
 * a fallback. A conversation is usually started by the system assistant
 * gesture (Jarvis as the default digital assistant → JarvisSession), the
 * app's mic button or the tile; "Hey Jarvis" is optional and OFF by default,
 * so the microphone is closed between conversations.
 *
 * Jarvis v3.0 — the hands-free voice mode.
 *
 *   WAITING  ── "Hey Jarvis" (openWakeWord, on-device) ──►  «بله عرفان!»
 *      ▲                                                        │
 *      │                                                        ▼
 *   «خدافظ» / 20 s silence  ◄──  LISTENING ─► THINKING (/api/converse)
 *                                    ▲            │ chat → SPEAKING ──┐
 *                                    │            │ task → ACTING     │
 *                                    └────────────┴── (agent loop,    │
 *                                                      «وایسا» stops) ◄┘
 *
 * A foreground service of type "microphone", so it keeps listening with the
 * screen off and while other apps are open. The wake-word mic is released
 * whenever the conversation (SpeechRecognizer) or TTS needs the audio path.
 */
class VoiceAssistantService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: JarvisApp
    private lateinit var wake: WakeWordEngine
    private lateinit var speaker: Speaker
    private lateinit var listener: Listener
    private val executor by lazy { AgentRuntime.executor(application) }

    private var conversationJob: Job? = null
    private var taskJob: Job? = null
    private var stopWatcher: Job? = null
    @Volatile private var stopRequestedByVoice = false
    @Volatile private var taskPaused = false
    @Volatile private var redirectCommand: String? = null
    @Volatile private var awaitingUserReply = false
    @Volatile private var lastVoiceTask = ""
    @Volatile private var lastVoiceDoneAt = 0L
    /** v3.3: mic opens only after Jarvis stopped talking and the speaker tail settled. */
    private val gate = ai.jarvis.core.voice.ListenGate(settleMs = 220L)

    /** v3.3: voice turns go to the same persistent store as the in-app chat. */
    private fun remember(role: String, content: String) = VoiceSession.remember(role, content)

    private suspend fun awaitMic() {
        val w = gate.waitMs(SystemClock.elapsedRealtime())
        if (w in 1..5_000) delay(w)
        gate.onMicOpen(SystemClock.elapsedRealtime())
    }
    private var foreground = false
    private var wakeLock: PowerManager.WakeLock? = null
    /** Language of the user's last utterance ("fa"/"en"/"mixed"), for local phrases. */
    @Volatile private var lastLang = "fa"
    private var conditionsReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        app = application as JarvisApp
        wake = WakeWordEngine(this)
        speaker = Speaker(this, app.bridge)
        listener = Listener(this)
        createChannel()
        scope.launch {
            VoiceSession.state.collect { s ->
                if (foreground) notify(VoiceSession.describe(s))
                StatusOverlay.update(s)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_CONVERSE -> startConversation(fromWake = false)
            ACTION_PAUSE_WAKE -> scope.launch {
                withContext(Dispatchers.IO) { wake.stop() }
                VoiceSession.set(VoiceSession.Phase.OFF)
                if (conversationJob?.isActive != true) shutdown()
            }
            ACTION_STOP_TASK -> if (conversationJob?.isActive == true) stopTask() else armWake()
            ACTION_END -> if (conversationJob?.isActive == true) endConversation() else armWake()
            ACTION_SHUTDOWN -> {
                scope.launch {
                    app.settings.setWakeWord(false)
                    shutdown()
                }
            }
            else -> if (conversationJob?.isActive != true) armWake()
        }
        return START_STICKY
    }

    // ---------------------------------------------------------------- wake word

    private fun armWake() {
        scope.launch {
            val snap = app.settings.snapshot()
            if (!snap.wakeWord) {
                unregisterConditions()
                VoiceSession.set(VoiceSession.Phase.OFF)
                if (conversationJob?.isActive != true) shutdown()
                return@launch
            }
            if (!hasMic()) {
                VoiceSession.error(t("اجازه‌ی میکروفون داده نشده؛ برنامه را باز کنید و اجازه بدهید.", "Microphone permission is missing. Open Jarvis and allow it."))
                shutdown()
                return@launch
            }
            registerConditions(snap)
            if (!wakeAllowedNow(snap)) {
                // Screen off / not charging: the microphone stays closed.
                withContext(Dispatchers.IO) { wake.stop() }
                VoiceSession.set(VoiceSession.Phase.WAITING, t("«Hey Jarvis» مکث شده (شرط‌ها)", "“Hey Jarvis” paused (conditions)"))
                if (foreground) notify(VoiceSession.describe(VoiceSession.state.value))
                return@launch
            }
            VoiceSession.set(VoiceSession.Phase.WAITING)
            wake.start(
                threshold = snap.wakeThreshold,
                profile = WakeProfile.parse(snap.wakeProfile),
                onWake = { scope.launch { startConversation(fromWake = true) } },
                onError = { msg ->
                    VoiceSession.error(msg)
                    // Retry once a little later (e.g. the mic was busy in a call).
                    scope.launch {
                        delay(15_000)
                        if (conversationJob?.isActive != true) armWake()
                    }
                },
            )
        }
    }

    /** "Only while the screen is on" / "only while charging" (Settings → Voice). */
    private fun wakeAllowedNow(snap: SettingsStore.Snapshot): Boolean {
        if (snap.wakeScreenOnly) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) return false
        }
        if (snap.wakeChargingOnly) {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val plugged = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            if (!bm.isCharging && plugged == 0) return false
        }
        return true
    }

    private fun registerConditions(snap: SettingsStore.Snapshot) {
        if (!snap.wakeScreenOnly && !snap.wakeChargingOnly) { unregisterConditions(); return }
        if (conditionsReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (conversationJob?.isActive != true) armWake()
            }
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, r, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        conditionsReceiver = r
    }

    private fun unregisterConditions() {
        conditionsReceiver?.let { runCatching { unregisterReceiver(it) } }
        conditionsReceiver = null
    }

    // ------------------------------------------------------------- conversation

    private fun startConversation(fromWake: Boolean) {
        if (conversationJob?.isActive == true) return
        conversationJob = scope.launch {
            withContext(Dispatchers.IO) { wake.stop() } // free the microphone
            acquireWakeLock()
            try {
                converse(fromWake)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "conversation crashed", e)
                VoiceSession.error("گفتگو با خطا تمام شد: ${e.message}")
            } finally {
                speaker.stop()
                stopWatcher?.cancel()
                gate.reset()
                releaseWakeLock()
                conversationJob = null
                // Back to waiting for "Hey Jarvis" (or off).
                scope.launch { armWake() }
            }
        }
    }

    private suspend fun converse(fromWake: Boolean) {
        val snap = app.settings.snapshot()
        VoiceSession.error(null)
        lastLang = if (snap.locale.startsWith("en")) "en" else "fa"

        // 1. «بله عرفان!»
        val greeting = "بله ${snap.userName}!"
        VoiceSession.set(VoiceSession.Phase.GREETING, greeting)
        VoiceSession.add(false, greeting)
        if (snap.userName == "عرفان") {
            gate.onSpeakStart()
            try { speaker.playRaw(R.raw.greeting_fa, snap) } finally { gate.onSpeakEnd(SystemClock.elapsedRealtime()) }
        } else speak(greeting, snap, show = false)

        // 2. Listen / think / answer / act, until goodbye or ~20 s of silence.
        // v3.3: one command per mic tap / wake word (old v3.0 behaviour); the
        // mic re-opens only when Jarvis asked a question, or with the opt-in
        // "continuous conversation" setting (v3.1/3.2 always re-listened).
        val continuous = snap.autoListen
        var lastActivity = SystemClock.elapsedRealtime()
        var errors = 0
        var unheard = 0
        var useAndroid = snap.sttEngine == "android"
        while (coroutineContext.isActive) {
            awaitMic()
            VoiceSession.set(VoiceSession.Phase.LISTENING)
            if (useAndroid) {
                when (val r = listener.listenOnce(snap.locale, onPartial = { VoiceSession.set(VoiceSession.Phase.LISTENING, it) })) {
                    is Listener.Result.Silence -> if (!continuous || SystemClock.elapsedRealtime() - lastActivity > SILENCE_END_MS) { endBySilence(); return }
                    is Listener.Result.Error -> {
                        errors++
                        if (r.code == android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY && errors < 4) { delay(400); continue }
                        if (errors >= 2 || r.code < 0) { speak(r.message, snap); return }
                        delay(600)
                    }
                    is Listener.Result.Text -> {
                        errors = 0
                        if (!handleText(r.text, snap)) return
                        lastActivity = SystemClock.elapsedRealtime()
                    }
                }
                continue
            }

            // Default path: record here, Gemini transcribes + answers in one call.
            val rec = AudioCapture.recordUtterance(startTimeoutMs = 7_000, endSilenceMs = 700, maxMs = 25_000)
            when (rec) {
                is AudioCapture.Result.NoSpeech -> {
                    if (!continuous || SystemClock.elapsedRealtime() - lastActivity > SILENCE_END_MS) { endBySilence(); return }
                }
                is AudioCapture.Result.Error -> {
                    // Microphone busy / failed: retry once before falling back to system recognizer.
                    Log.w(TAG, "capture failed: ${rec.message}")
                    errors++
                    if (errors == 1) { delay(350); continue }
                    if (errors >= 3) { speak(rec.message, snap); return }
                    useAndroid = true
                }
                is AudioCapture.Result.Audio -> {
                    VoiceSession.set(VoiceSession.Phase.THINKING)
                    val resp: ConverseResponse = try {
                        app.bridge.converseAudio(rec.wav, VoiceSession.recentTurns(6), snap.locale, snap.userName, sessionState = VoiceSession.sessionState())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors++
                        speak(e.message ?: t("ارتباط با سرور برقرار نشد.", "Couldn't reach the server."), snap)
                        if (errors >= 2) return
                        continue
                    }
                    errors = 0
                    val heard = resp.transcript.orEmpty().trim()
                    if (resp.empty || heard.isEmpty()) {
                        // v3.3: the phone heard speech but the server found none
                        // (quiet A15 mic): say so once instead of silently
                        // waiting, which felt like "it didn't hear me".
                        if (rec.speechMs >= 400 && unheard++ < 1) {
                            speak(t("ببخشید، نشنیدم. یه بار دیگه بگو.", "Sorry, I didn't catch that. Say it again?"), snap)
                            continue
                        }
                        if (!continuous || SystemClock.elapsedRealtime() - lastActivity > SILENCE_END_MS) { endBySilence(); return }
                        continue
                    }
                    unheard = 0
                    resp.lang?.takeIf { it.isNotBlank() }?.let { lastLang = it }
                    if (VoiceIntents.isWakeName(heard)) {
                        val dec = TurnSpeech.decide(null, lastLine = VoiceSession.lastAssistantLine(), userText = heard, persian = lastLang != "en")
                        if (dec.speak) { VoiceSession.add(true, heard); remember("user", heard); remember("assistant", dec.text); speak(dec.text, snap) }
                        lastActivity = SystemClock.elapsedRealtime(); continue
                    }
                    if (!UtteranceGate.isActionable(heard, awaitingUserReply)) continue
                    val normHeard = VoiceIntents.normalize(heard)
                    if (VoiceSession.isDuplicateTask(heard) || (normHeard == lastVoiceTask && SystemClock.elapsedRealtime() - lastVoiceDoneAt < 5_000L)) {
                        if (!continuous) return; continue
                    }
                    VoiceSession.add(true, heard)
                    lastActivity = SystemClock.elapsedRealtime()
                    if (VoiceIntents.isStop(heard) && heard.length < 20 && !resp.isTask) return
                    if (!handleResponse(heard, resp, snap)) return
                    lastActivity = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    private suspend fun endBySilence() {
        VoiceSession.set(VoiceSession.Phase.OFF)
    }

    /** Android-recognizer path: text first, then /api/converse. */
    private suspend fun handleText(text: String, snap: SettingsStore.Snapshot, alreadyLogged: Boolean = false): Boolean {
        if (VoiceIntents.isWakeName(text)) {
            val dec = TurnSpeech.decide(null, lastLine = VoiceSession.lastAssistantLine(), userText = text, persian = lastLang != "en")
            if (dec.speak) {
                if (!alreadyLogged) VoiceSession.add(true, text)
                remember("user", text); remember("assistant", dec.text); speak(dec.text, snap)
            }
            return true
        }
        if (!UtteranceGate.isActionable(text, awaitingUserReply) && !VoiceIntents.isGoodbye(text) && !VoiceIntents.isStop(text)) return true
        val normText = VoiceIntents.normalize(text)
        if (VoiceSession.isDuplicateTask(text) || (normText == lastVoiceTask && SystemClock.elapsedRealtime() - lastVoiceDoneAt < 5_000L)) return snap.autoListen
        if (!alreadyLogged) VoiceSession.add(true, text)
        if (VoiceIntents.isGoodbye(text)) {
            speak("خدانگهدار ${snap.userName}!", snap)
            return false
        }
        if (VoiceIntents.isStop(text) && text.length < 20) {
            speak("باشه.", snap)
            return false
        }
        VoiceSession.set(VoiceSession.Phase.THINKING)
        val resp: ConverseResponse = try {
            app.bridge.converse(ConverseRequest(text, VoiceSession.recentTurns(6), snap.locale, snap.userName, sessionState = VoiceSession.sessionState()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            speak(e.message ?: "ارتباط با سرور برقرار نشد.", snap)
            return snap.autoListen
        }
        return handleResponse(text, resp, snap)
    }

    /**
     * One answered turn. Returns true only when the mic should open again:
     * Jarvis asked a question, the task waits for an answer, or continuous
     * conversation is on (v3.3 TurnPolicy).
     */
    private suspend fun handleResponse(userText: String, resp: ConverseResponse, snap: SettingsStore.Snapshot): Boolean {
        remember("user", userText)
        val persian = lastLang != "en"
        if (resp.endConversation) {
            val dec = TurnSpeech.decide(resp, lastLine = VoiceSession.lastAssistantLine(), userText = userText, persian = persian)
            val bye = if (dec.speak) dec.text else t("خدانگهدار ${snap.userName}!", "Goodbye!")
            remember("assistant", bye)
            speak(bye, snap)
            awaitingUserReply = false
            return false
        }
        if (!resp.isTask) {
            val dec = TurnSpeech.decide(resp, lastLine = VoiceSession.lastAssistantLine(), userText = userText, persian = persian)
            if (dec.speak) { remember("assistant", dec.text); speak(dec.text, snap) }
            awaitingUserReply = dec.speak && TurnPolicy.asksQuestion(dec.text)
            return TurnPolicy.keepListening(snap.autoListen, dec.text)
        }

        VoiceSession.beginTask(resp.taskGoal)
        val run = runTask(resp.taskGoal, snap)
        VoiceSession.recordTaskOutcome(resp.taskGoal, run.result?.reason ?: StopReason.CANCELLED, run.lastStep)
        val nextCommand = redirectCommand
        redirectCommand = null
        if (!nextCommand.isNullOrBlank()) {
            remember("assistant", run.note)
            if (VoiceIntents.isGoodbye(nextCommand)) {
                speak(t("خدانگهدار ${snap.userName}!", "Goodbye!"), snap)
                return false
            }
            return handleText(nextCommand, snap, alreadyLogged = true)
        }
        val result = run.result
        if (result?.reason == StopReason.DONE) {
            lastVoiceTask = VoiceIntents.normalize(userText)
            lastVoiceDoneAt = SystemClock.elapsedRealtime()
        }
        val dec = TurnSpeech.decide(resp, result, lastLine = VoiceSession.lastAssistantLine(), userText = userText, persian = persian)
        val prefix = if (dec.speak) dec.text + "\n" else ""
        remember("assistant", prefix + run.note)
        if (dec.speak) speak(dec.text, snap)
        if (result?.pausedForUser == true) { awaitingUserReply = false; return false }
        val waiting = result?.reason == StopReason.NEEDS_USER
        awaitingUserReply = waiting || (dec.speak && TurnPolicy.asksQuestion(dec.text))
        return TurnPolicy.keepListening(snap.autoListen, dec.text, waitingForUser = waiting)
    }

    /** A local phrase in the language the user is speaking. */
    private fun t(fa: String, en: String) = if (lastLang == "en") en else fa

    private fun describeResult(result: RunResult?, snap: SettingsStore.Snapshot): String {
        if (result == null) return if (stopRequestedByVoice) t("باشه، متوقف شد.", "OK, stopped.") else t("متوقف شد.", "Stopped.")
        val speech = result.speech.trim()
        return when (result.reason) {
            StopReason.DONE -> speech.ifBlank { t("انجام شد.", "Done.") }
            StopReason.NEEDS_USER -> speech.ifBlank { t("ادامه‌اش با خودته ${snap.userName}.", "You take it from here.") }
            StopReason.MAX_ITERATIONS -> t("به سقف مراحل رسیدم و کار کامل نشد.", "I hit the step limit before finishing.")
            StopReason.FAILED -> if (speech.isBlank()) t("نشد، یه مشکلی پیش اومد.", "That didn't work.") else t("نشد. ", "That didn't work. ") + speech
            StopReason.CANCELLED -> t("باشه، ولش کردم.", "OK, I dropped it.")
        }
    }

    // --------------------------------------------------------------------- task

    private class TaskRun(val result: RunResult?, val note: String, val lastStep: String? = null)

    private suspend fun waitWhilePaused() {
        while (taskPaused && conversationJob?.isActive == true) { delay(80) }
    }

    private suspend fun runTask(goal: String, snap: SettingsStore.Snapshot): TaskRun = coroutineScope {
        stopRequestedByVoice = false
        taskPaused = false
        redirectCommand = null
        var stepNo = 0
        VoiceSession.add(VoiceSession.Kind.STEP, goal)
        VoiceSession.set(VoiceSession.Phase.ACTING, t("شروع…", "Starting…"))

        val device = object : Device {
            override suspend fun execute(step: Step): StepOutcome = executor.execute(step)
            override suspend fun deviceState() = executor.deviceState()
            override suspend fun initialSnapshot(): StepOutcome = executor.initialSnapshot()
            override suspend fun observeWithVision(): StepOutcome = executor.observeWithVision()
            override fun needsConfirmation(step: Step): Boolean = snap.confirmRisky && executor.needsConfirmation(step)
            override suspend fun confirm(step: Step): Boolean {
                val label = StepLabels.describe(step, lastLang != "en")
                val answer = askByVoice(t("«$label» رو انجام بدم؟ بگو آره یا نه.", "Should I do “$label”? Say yes or no."), snap) ?: return false
                return VoiceIntents.yesNo(answer) == true
            }
        }
        val ui = object : Ui {
            override suspend fun say(text: String) { VoiceSession.set(VoiceSession.Phase.ACTING, text) }
            override suspend fun askUser(question: String, options: List<String>, secret: Boolean): String? {
                if (secret) {
                    speak(t("این یکی رو باید خودت روی صفحه وارد کنی.", "You need to enter this one on the screen yourself."), snap)
                    return null
                }
                val q = if (options.isEmpty()) question else "$question ${options.joinToString("، ")}"
                return askByVoice(q, snap)
            }
            override suspend fun onStep(step: Step, outcome: StepOutcome) {
                stepNo++
                val mark = if (outcome.ok) "" else " ✗"
                val line = (if (ai.jarvis.app.ui.UiLang.isFa()) "مرحله $stepNo: " else "Step $stepNo: ") + StepLabels.describe(step) + mark
                VoiceSession.set(VoiceSession.Phase.ACTING, line)
            }
        }

        val loop = AgentLoop(planner = app.bridge, device = device, ui = ui, maxIterations = snap.maxIterations, pauseCheck = { waitWhilePaused() })
        val work = async { loop.run(goal, VoiceSession.recentTurns(6), snap.locale) }
        taskJob = work
        if (snap.stopListen || snap.bargeInEnabled) startStopWatcher(snap)
        val result = try {
            work.await()
        } catch (e: CancellationException) {
            coroutineContext.ensureActive()
            null
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { stopWatcher?.cancelAndJoin() }
            stopWatcher = null
            taskJob = null
            taskPaused = false
        }
        val outcomes = result?.outcomes ?: loop.stepLog
        val lastStep = outcomes.lastOrNull()?.step?.let { TaskNote.label(it) }
        val note = if (result != null) TaskNote.format(goal, result) else TaskNote.format(goal, loop.stepLog, null)
        TaskRun(result, note, lastStep)
    }

    private fun startStopWatcher(snap: SettingsStore.Snapshot) {
        stopWatcher?.cancel()
        stopWatcher = scope.launch {
            val w = gate.waitMs(SystemClock.elapsedRealtime())
            if (w in 1..5_000) delay(w)
            try {
                while (isActive && taskJob?.isActive == true) {
                    if (snap.sttEngine == "android") {
                        when (val r = listener.listenOnce(snap.locale, silenceMs = 700, onPartial = { p ->
                            if (snap.stopListen && VoiceIntents.isStop(p)) { stopRequestedByVoice = true; taskJob?.cancel() }
                        })) {
                            is Listener.Result.Text -> {
                                val text = r.text.trim()
                                when {
                                    text.isEmpty() || VoiceIntents.isWakeName(text) -> Unit
                                    (snap.stopListen && VoiceIntents.isStop(text)) || VoiceIntents.isGoodbye(text) -> {
                                        VoiceSession.add(true, text); stopRequestedByVoice = true; taskJob?.cancel()
                                    }
                                    snap.bargeInEnabled && UtteranceGate.isActionable(text) -> {
                                        VoiceSession.add(true, text); redirectCommand = text; stopRequestedByVoice = true; taskJob?.cancel()
                                    }
                                }
                            }
                            is Listener.Result.Error -> delay(if (r.code == android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 350 else 1000)
                            is Listener.Result.Silence -> delay(100)
                        }
                        continue
                    }
                    when (val r = AudioCapture.recordUtterance(
                        startTimeoutMs = 60_000,
                        endSilenceMs = 380,
                        maxMs = 5_000,
                        onSpeechStart = {
                            if (TurnSpeech.BargeInPolicy.onSpeechOnset(snap.bargeInEnabled, snap.stopListen) == TurnSpeech.BargeInAction.STOP_VOICE) {
                                speaker.stop(); taskPaused = true
                            }
                        },
                    )) {
                        is AudioCapture.Result.Audio -> {
                            val text = runCatching { app.bridge.stt(r.wav).transcript }.getOrDefault("").trim()
                            when {
                                text.isEmpty() || VoiceIntents.isWakeName(text) -> taskPaused = false
                                (snap.stopListen && VoiceIntents.isStop(text)) || VoiceIntents.isGoodbye(text) -> {
                                    VoiceSession.add(true, text); stopRequestedByVoice = true; taskJob?.cancel()
                                }
                                snap.bargeInEnabled && UtteranceGate.isActionable(text) -> {
                                    VoiceSession.add(true, text); redirectCommand = text; stopRequestedByVoice = true; taskJob?.cancel()
                                }
                                else -> taskPaused = false
                            }
                        }
                        is AudioCapture.Result.Error -> { taskPaused = false; delay(600) }
                        is AudioCapture.Result.NoSpeech -> taskPaused = false
                    }
                }
            } finally {
                taskPaused = false
            }
        }
    }

    /** Pauses the stop-watcher, asks by voice, returns the answer (null = no answer). */
    private suspend fun askByVoice(question: String, snap: SettingsStore.Snapshot): String? {
        stopWatcher?.cancelAndJoin()
        stopWatcher = null
        try {
            speak(question, snap)
            awaitMic()
            repeat(2) {
                VoiceSession.set(VoiceSession.Phase.LISTENING, question)
                val text: String? = if (snap.sttEngine == "android") {
                    (listener.listenOnce(snap.locale) as? Listener.Result.Text)?.text
                } else {
                    when (val r = AudioCapture.recordUtterance(startTimeoutMs = 7_000, endSilenceMs = 800, maxMs = 12_000)) {
                        is AudioCapture.Result.Audio -> {
                            VoiceSession.set(VoiceSession.Phase.THINKING)
                            runCatching { app.bridge.stt(r.wav).transcript }.getOrNull()?.takeIf { it.isNotBlank() }
                        }
                        else -> null
                    }
                }
                if (text != null) {
                    VoiceSession.add(true, text)
                    if (VoiceIntents.isStop(text)) { stopRequestedByVoice = true; return null }
                    return text
                }
            }
            return null
        } finally {
            if ((snap.stopListen || snap.bargeInEnabled) && taskJob?.isActive == true) startStopWatcher(snap)
            VoiceSession.set(VoiceSession.Phase.ACTING, t("ادامه…", "Continuing…"))
        }
    }

    private fun stopTask() {
        taskJob?.cancel()
        speaker.stop()
    }

    private fun endConversation() {
        conversationJob?.cancel()
    }

    // -------------------------------------------------------------------- speech

    private suspend fun speak(text: String, snap: SettingsStore.Snapshot, show: Boolean = true) {
        if (text.isBlank()) return
        if (show) VoiceSession.add(false, text)
        VoiceSession.set(VoiceSession.Phase.SPEAKING, text)
        gate.onSpeakStart()
        try { speaker.speak(text, snap) } finally { gate.onSpeakEnd(SystemClock.elapsedRealtime()) }
    }

    // ----------------------------------------------------------- foreground/notif

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun goForeground(): Boolean {
        if (foreground) return true
        if (!hasMic()) {
            VoiceSession.error("اجازه‌ی میکروفون داده نشده است.")
            return false
        }
        return try {
            val n = buildNotification(VoiceSession.describe(VoiceSession.state.value))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
            foreground = true
            true
        } catch (e: Exception) {
            // Android 12+ refuses a microphone service started from the
            // background (e.g. right after boot). Opening the app fixes it.
            Log.w(TAG, "startForeground refused: ${e.message}")
            VoiceSession.error("اندروید اجازه نداد شنود از پس‌زمینه شروع شود؛ یک بار برنامه را باز کنید.")
            false
        }
    }

    private fun buildNotification(text: String): Notification {
        fun pi(action: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, VoiceAssistantService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Jarvis")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val phase = VoiceSession.state.value.phase
        if (phase == VoiceSession.Phase.ACTING) b.addAction(0, getString(R.string.notif_stop_task), pi(ACTION_STOP_TASK, 2))
        if (phase == VoiceSession.Phase.WAITING || phase == VoiceSession.Phase.OFF) {
            b.addAction(0, getString(R.string.notif_talk), pi(ACTION_CONVERSE, 3))
        } else {
            b.addAction(0, getString(R.string.notif_end), pi(ACTION_END, 4))
        }
        if (phase == VoiceSession.Phase.WAITING) b.addAction(0, getString(R.string.notif_wake_off), pi(ACTION_SHUTDOWN, 5))
        return b.build()
    }

    private fun notify(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    setSound(null, null)
                },
            )
        }
    }

    private fun acquireWakeLock() {
        // Keeps the CPU awake during a conversation with the screen off.
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:conversation").apply {
            setReferenceCounted(false)
            acquire(10 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun shutdown() {
        unregisterConditions()
        conversationJob?.cancel()
        wake.stop()
        VoiceSession.set(VoiceSession.Phase.OFF)
        StatusOverlay.hide()
        foreground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        unregisterConditions()
        scope.cancel()
        wake.release()
        speaker.shutdown()
        releaseWakeLock()
        StatusOverlay.hide()
        VoiceSession.set(VoiceSession.Phase.OFF)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JarvisVoice"
        const val CHANNEL = "jarvis_voice"
        const val NOTIFICATION_ID = 43
        const val SILENCE_END_MS = 20_000L
        const val ACTION_ARM = "ai.jarvis.app.voice.ARM"
        const val ACTION_CONVERSE = "ai.jarvis.app.voice.CONVERSE"
        const val ACTION_STOP_TASK = "ai.jarvis.app.voice.STOP_TASK"
        const val ACTION_END = "ai.jarvis.app.voice.END"
        const val ACTION_SHUTDOWN = "ai.jarvis.app.voice.SHUTDOWN"
        const val ACTION_PAUSE_WAKE = "ai.jarvis.app.voice.PAUSE_WAKE"

        private fun send(context: Context, action: String): Boolean {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                VoiceSession.error("اجازه‌ی میکروفون داده نشده است.")
                return false
            }
            return try {
                val i = Intent(context, VoiceAssistantService::class.java).setAction(action)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i) else context.startService(i)
                true
            } catch (e: Exception) {
                Log.w(TAG, "could not start voice service: ${e.message}")
                false
            }
        }

        /** Starts waiting for "Hey Jarvis" (if enabled in Settings). */
        fun arm(context: Context) = send(context, ACTION_ARM)

        /** Starts a conversation right now (tile, app button, assistant gesture). */
        fun converseNow(context: Context) = send(context, ACTION_CONVERSE)

        /** Releases the wake-word microphone without changing the setting (voice training). */
        fun pauseWake(context: Context) {
            runCatching { context.startService(Intent(context, VoiceAssistantService::class.java).setAction(ACTION_PAUSE_WAKE)) }
        }

        /** Ends the current conversation (overlay closed, «پایان»). */
        fun end(context: Context) {
            runCatching { context.startService(Intent(context, VoiceAssistantService::class.java).setAction(ACTION_END)) }
        }

        /** Stops the running phone task only. */
        fun stopTask(context: Context) {
            runCatching { context.startService(Intent(context, VoiceAssistantService::class.java).setAction(ACTION_STOP_TASK)) }
        }

        /**
         * After a reboot on Android 14+, a microphone service may not start
         * from the background. One tap on this notification opens Jarvis,
         * which arms "Hey Jarvis" from the foreground.
         */
        fun remindToArm(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Jarvis — حالت صوتی", NotificationManager.IMPORTANCE_LOW))
            }
            val open = PendingIntent.getActivity(
                context, 7, Intent(context, MainActivity::class.java).putExtra("arm_wake", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Jarvis")
                .setContentText("برای روشن شدن «Hey Jarvis» بعد از راه‌اندازی، اینجا بزن.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            runCatching { nm.notify(NOTIFICATION_ID + 1, n) }
        }

        fun shutdown(context: Context) {
            runCatching { context.startService(Intent(context, VoiceAssistantService::class.java).setAction(ACTION_SHUTDOWN)) }
        }
    }
}
