package ai.jarvis.app.conversation

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
import ai.jarvis.app.voice.Listener
import ai.jarvis.app.voice.Speaker
import ai.jarvis.app.voice.WakeWordEngine
import ai.jarvis.core.AgentLoop
import ai.jarvis.core.ConversationHistory
import ai.jarvis.core.ConverseRequest
import ai.jarvis.core.ConverseResponse
import ai.jarvis.core.Device
import ai.jarvis.core.RunResult
import ai.jarvis.core.Step
import ai.jarvis.core.StepOutcome
import ai.jarvis.core.StopReason
import ai.jarvis.core.Ui
import ai.jarvis.core.voice.VoiceIntents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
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
    private val history = ConversationHistory()
    private var foreground = false
    private var wakeLock: PowerManager.WakeLock? = null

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
                if (s.phase == VoiceSession.Phase.OFF || s.phase == VoiceSession.Phase.WAITING) StatusOverlay.hide()
                else StatusOverlay.show("Jarvis · ${VoiceSession.describe(s)}")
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
            ACTION_STOP_TASK -> stopTask()
            ACTION_END -> endConversation()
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
                VoiceSession.set(VoiceSession.Phase.OFF)
                if (conversationJob?.isActive != true) shutdown()
                return@launch
            }
            if (!hasMic()) {
                VoiceSession.error("اجازه‌ی میکروفون داده نشده؛ برنامه را باز کنید و اجازه بدهید.")
                shutdown()
                return@launch
            }
            VoiceSession.set(VoiceSession.Phase.WAITING)
            wake.start(
                threshold = snap.wakeThreshold,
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
                history.clear()
                releaseWakeLock()
                conversationJob = null
                // Back to waiting for "Hey Jarvis" (or off).
                scope.launch { armWake() }
            }
        }
    }

    private suspend fun converse(fromWake: Boolean) {
        val snap = app.settings.snapshot()
        VoiceSession.clearLines()
        VoiceSession.error(null)

        // 1. «بله عرفان!»
        VoiceSession.set(VoiceSession.Phase.GREETING, "بله ${snap.userName}!")
        val greeting = "بله ${snap.userName}!"
        VoiceSession.add(false, greeting)
        if (snap.userName == "عرفان" && snap.locale.startsWith("fa")) speaker.playRaw(R.raw.greeting_fa)
        else speak(greeting, snap, show = false)

        // 2. Listen / think / answer / act, until goodbye or 20 s of silence.
        var lastActivity = SystemClock.elapsedRealtime()
        var errors = 0
        while (coroutineContext.isActive) {
            VoiceSession.set(VoiceSession.Phase.LISTENING)
            val r = listener.listenOnce(
                snap.locale,
                onPartial = { VoiceSession.set(VoiceSession.Phase.LISTENING, it) },
            )
            when (r) {
                is Listener.Result.Silence -> {
                    if (SystemClock.elapsedRealtime() - lastActivity > SILENCE_END_MS) {
                        VoiceSession.add(false, "(سکوت — تا «Hey Jarvis» بعدی)")
                        return
                    }
                }
                is Listener.Result.Error -> {
                    errors++
                    if (r.code == android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY && errors < 4) {
                        delay(400)
                        continue
                    }
                    if (errors >= 2 || r.code < 0) {
                        speak(r.message, snap)
                        return
                    }
                    delay(600)
                }
                is Listener.Result.Text -> {
                    errors = 0
                    val keepGoing = handleUtterance(r.text, snap)
                    lastActivity = SystemClock.elapsedRealtime()
                    if (!keepGoing) return
                }
            }
        }
    }

    /** One user utterance. Returns false when the conversation should end. */
    private suspend fun handleUtterance(text: String, snap: SettingsStore.Snapshot): Boolean {
        VoiceSession.add(true, text)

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
            app.bridge.converse(ConverseRequest(text, history.recent(12), snap.locale, snap.userName))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            speak(e.message ?: "ارتباط با سرور برقرار نشد.", snap)
            return true
        }
        history.add("user", text)

        if (resp.endConversation) {
            speak(resp.replyText, snap)
            return false
        }
        if (!resp.isTask) {
            history.add("assistant", resp.replyText)
            speak(resp.replyText, snap)
            return true
        }

        // A phone task: short acknowledgement, then act visibly.
        if (resp.replyText.isNotBlank()) speak(resp.replyText, snap)
        val result = runTask(resp.taskGoal, snap)
        val spoken = describeResult(result, snap)
        history.add("assistant", spoken)
        speak(spoken, snap)
        // pause_for_user (OTP / final pay): the screen is the user's now; a
        // listening mic would only get in the way.
        return !(result?.pausedForUser ?: false)
    }

    private fun describeResult(result: RunResult?, snap: SettingsStore.Snapshot): String {
        if (result == null) return if (stopRequestedByVoice) "باشه، متوقف شد." else "متوقف شد."
        val speech = result.speech.trim()
        return when (result.reason) {
            StopReason.DONE -> speech.ifBlank { "انجام شد." }
            StopReason.NEEDS_USER -> speech.ifBlank { "ادامه‌اش با خودته ${snap.userName}." }
            StopReason.MAX_ITERATIONS -> "به سقف مراحل رسیدم و کار کامل نشد."
            StopReason.FAILED -> if (speech.isBlank()) "نشد، یه مشکلی پیش اومد." else "نشد. $speech"
            StopReason.CANCELLED -> "باشه، ولش کردم."
        }
    }

    // --------------------------------------------------------------------- task

    private suspend fun runTask(goal: String, snap: SettingsStore.Snapshot): RunResult? = coroutineScope {
        stopRequestedByVoice = false
        var stepNo = 0
        VoiceSession.add(false, "⚙ $goal")
        VoiceSession.set(VoiceSession.Phase.ACTING, "شروع…")

        val device = object : Device {
            override suspend fun execute(step: Step): StepOutcome = executor.execute(step)
            override suspend fun deviceState() = executor.deviceState()
            override fun needsConfirmation(step: Step): Boolean = snap.confirmRisky && executor.needsConfirmation(step)
            override suspend fun confirm(step: Step): Boolean {
                val label = StepLabels.describe(step)
                val answer = askByVoice("«$label» رو انجام بدم؟ بگو آره یا نه.", snap) ?: return false
                return VoiceIntents.yesNo(answer) == true
            }
        }
        val ui = object : Ui {
            override suspend fun say(text: String) {
                VoiceSession.set(VoiceSession.Phase.ACTING, text)
            }
            override suspend fun askUser(question: String, options: List<String>, secret: Boolean): String? {
                if (secret) {
                    speak("این یکی رو باید خودت روی صفحه وارد کنی.", snap)
                    return null
                }
                val q = if (options.isEmpty()) question else "$question ${options.joinToString("، ")}"
                return askByVoice(q, snap)
            }
            override suspend fun onStep(step: Step, outcome: StepOutcome) {
                stepNo++
                val mark = if (outcome.ok) "" else " ✗"
                VoiceSession.set(VoiceSession.Phase.ACTING, "مرحله $stepNo: ${StepLabels.describe(step)}$mark")
            }
        }

        val loop = AgentLoop(planner = app.bridge, device = device, ui = ui, maxIterations = snap.maxIterations)
        val work = async { loop.run(goal, history.recent(12), snap.locale) }
        taskJob = work
        if (snap.stopListen) startStopWatcher(snap)
        val result = try {
            work.await()
        } catch (e: CancellationException) {
            coroutineContext.ensureActive() // the whole conversation was cancelled → propagate
            null // only the task was stopped («وایسا» / notification)
        } finally {
            stopWatcher?.cancel()
            stopWatcher = null
            taskJob = null
        }
        result
    }

    /** While a task runs: listen for «بسه / وایسا» and cancel it. */
    private fun startStopWatcher(snap: SettingsStore.Snapshot) {
        stopWatcher?.cancel()
        stopWatcher = scope.launch {
            delay(1200) // let the acknowledgement finish echoing
            while (isActive && taskJob?.isActive == true) {
                when (val r = listener.listenOnce(snap.locale, silenceMs = 900, onPartial = { p ->
                    if (VoiceIntents.isStop(p)) { stopRequestedByVoice = true; taskJob?.cancel() }
                })) {
                    is Listener.Result.Text -> if (VoiceIntents.isStop(r.text)) {
                        stopRequestedByVoice = true
                        taskJob?.cancel()
                    }
                    is Listener.Result.Error -> delay(if (r.code == android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 500 else 3000)
                    is Listener.Result.Silence -> delay(150)
                }
            }
        }
    }

    /** Pauses the stop-watcher, asks by voice, returns the answer (null = no answer). */
    private suspend fun askByVoice(question: String, snap: SettingsStore.Snapshot): String? {
        stopWatcher?.cancel()
        stopWatcher = null
        try {
            speak(question, snap)
            repeat(2) {
                VoiceSession.set(VoiceSession.Phase.LISTENING, question)
                when (val r = listener.listenOnce(snap.locale)) {
                    is Listener.Result.Text -> {
                        VoiceSession.add(true, r.text)
                        if (VoiceIntents.isStop(r.text)) { stopRequestedByVoice = true; return null }
                        return r.text
                    }
                    else -> Unit
                }
            }
            return null
        } finally {
            if (snap.stopListen && taskJob?.isActive == true) startStopWatcher(snap)
            VoiceSession.set(VoiceSession.Phase.ACTING, "ادامه…")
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
        speaker.speak(text, snap)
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
        if (phase == VoiceSession.Phase.ACTING) b.addAction(0, "توقف کار", pi(ACTION_STOP_TASK, 2))
        if (phase == VoiceSession.Phase.WAITING || phase == VoiceSession.Phase.OFF) {
            b.addAction(0, "صحبت کن", pi(ACTION_CONVERSE, 3))
        } else {
            b.addAction(0, "پایان گفتگو", pi(ACTION_END, 4))
        }
        b.addAction(0, "خاموش", pi(ACTION_SHUTDOWN, 5))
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
                NotificationChannel(CHANNEL, "Jarvis — حالت صوتی", NotificationManager.IMPORTANCE_LOW).apply {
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
        conversationJob?.cancel()
        wake.stop()
        VoiceSession.set(VoiceSession.Phase.OFF)
        StatusOverlay.hide()
        foreground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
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
