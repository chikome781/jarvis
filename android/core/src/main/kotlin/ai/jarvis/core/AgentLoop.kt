package ai.jarvis.core

import kotlinx.coroutines.CancellationException

/**
 * The agent loop — the single most important fix over v3.
 *
 * v3 ran `plan.steps` once and stopped. `read_screen` existed but its result
 * was thrown away, so a plan that mis-targeted a button failed permanently and
 * the model never saw the screen. That is why the app felt like "an offline
 * app with a fixed command list".
 *
 * This loop is:
 *
 *     plan -> execute steps -> collect observations -> replan -> ...
 *
 * and it stops for exactly one of five reasons, all of which are reported to
 * the user honestly:
 *
 *   DONE            the model said the task is finished
 *   NEEDS_USER      the model asked a question (ask_user / pause_for_user)
 *   MAX_ITERATIONS  the budget ran out — we say so, we do not pretend
 *   FAILED          a step failed and the model could not recover
 *   CANCELLED       the user stopped it
 *
 * It is pure Kotlin with injected dependencies, so the whole thing is unit
 * tested without a phone (see AgentLoopTest).
 */

/** What the loop needs from the network. */
interface Planner {
    suspend fun plan(request: PlanRequest): PlanResponse
}

/** What the loop needs from the device. */
interface Device {
    /** Runs one step. Must never throw; failures come back as ok=false. */
    suspend fun execute(step: Step): StepOutcome

    /** Current device state, or null when it cannot be read. */
    suspend fun deviceState(): kotlinx.serialization.json.JsonObject?

    /** True when the step needs a human "yes" before it may run. */
    fun needsConfirmation(step: Step): Boolean

    /** Asks the user to confirm. Returns false to skip the step. */
    suspend fun confirm(step: Step): Boolean

    /**
     * v3.3: a fresh read of the whole screen (all windows, dialogs, toasts),
     * taken after the last action. The loop calls it itself; the model does
     * not have to remember to.
     */
    suspend fun observe(): StepOutcome = execute(Step("read_screen"))

    /**
     * Optional snapshot captured before iteration 0 so the planner immediately sees
     * the live screen (text tree + JPEG image). Default returns null to preserve unit tests.
     */
    suspend fun initialSnapshot(): StepOutcome? = null

    /**
     * Screen read used after state-changing steps or failures. Defaults to [observe]
     * for unit-test fakes; real devices attach a 1:1 JPEG screenshot with the tree.
     */
    suspend fun observeWithVision(): StepOutcome = observe()
}

/** v3.3: which actions change the phone (and therefore need a fresh look before "done"). */
object ActionKinds {
    val passive = setOf(
        "read_screen", "screenshot", "wait", "get_device_state", "get_battery", "list_apps", "list_files",
        "speak", "notify", "ask_user", "pause_for_user", "finish", "copy_to_clipboard",
    )

    fun changesState(action: String) = action !in passive
}

/** v3.3: never let a success sentence stand next to an error dialog on screen. */
object TruthGuard {
    private val success = Regex(
        "انجام شد|ارسال شد|فرستادم|فرستاده شد|فرستاده‌شد|تایپ کردم|نوشتم|زدم|ثبت شد|\\bdone\\b|\\bsent\\b|completed|successfully",
        RegexOption.IGNORE_CASE,
    )

    fun claimsSuccess(text: String) = success.containsMatchIn(text)

    fun honest(alert: String, persian: Boolean) =
        if (persian) "انجام نشد. روی صفحه این پیام هست: «$alert»"
        else "It didn't go through. The screen says: “$alert”"
}

/** What the loop needs from the user interface. */
interface Ui {
    suspend fun say(text: String)
    suspend fun askUser(question: String, options: List<String>, secret: Boolean): String?
    suspend fun onStep(step: Step, outcome: StepOutcome)
}

class AgentLoop(
    private val planner: Planner,
    private val device: Device,
    private val ui: Ui,
    private val maxIterations: Int = 40,
    private val maxStepsPerPlan: Int = 8,
    /** v3.2: the same action+params failing this many times in a row stops the run. */
    private val maxSameFailures: Int = 3,
    /** Optional suspend hook checked before planner/device calls for voice barge-in pause. */
    private val pauseCheck: (suspend () -> Unit)? = null,
) {

    private val log = java.util.Collections.synchronizedList(mutableListOf<StepOutcome>())

    /**
     * v3.2: the steps of the current (or last) run so far, with their real
     * params. Readable after the run was cancelled, so the caller can still
     * write "what happened" into the conversation history.
     */
    val stepLog: List<StepOutcome> get() = synchronized(log) { log.toList() }

    /** Actions that only look; a success of one of these does not break a repeated-failure streak. */
    private val passive = setOf("read_screen", "screenshot", "wait")

    /**
     * Runs one user command to completion.
     *
     * v3.3 verification rule: after any state-changing step the loop reads the
     * screen itself and sends it with the next plan call. A `finish` (or
     * done=true) that arrives in the same batch as state-changing steps is NOT
     * accepted: the steps run, the screen is read, and the model is asked again
     * with that fresh screen. A success sentence is never spoken unless the
     * last observation came after the last action, and never next to an error
     * dialog/toast the screen shows (TruthGuard).
     *
     * @param utterance what the user said (the whole goal; it stays pinned in the history)
     * @param history   previous turns, oldest first
     * @param locale    BCP-47 tag, e.g. "fa-IR"
     */
    suspend fun run(
        utterance: String,
        history: List<Turn> = emptyList(),
        locale: String = "fa-IR",
    ): RunResult {
        log.clear()
        val outcomes = log
        val conversation = history.toMutableList()
        val goalIndex = conversation.size
        conversation += Turn("user", utterance)
        var lastFailSig: String? = null
        var sameFailures = 0
        val persian = locale.startsWith("fa", ignoreCase = true)

        var iteration = 0
        var lastSpeech = ""
        var observation: Observation? = null
        var screenImage: String? = null
        var mode = "plan"
        /** A state-changing step ran and the screen has not been read since. */
        var actedSinceLook = false
        /** The alert on the latest screen read (null when the screen was clean). */
        var lastAlert: String? = null
        /** The model has seen a screen read taken after the last action. */
        var modelSawFreshScreen = true
        var lastScreenFp: String? = null
        var lastSuccessSig: String? = null
        var sameNoChangeStreak = 0
        val recentCycle = ArrayDeque<Pair<String, String>>()

        val initSnap = runCatching { device.initialSnapshot() }.getOrNull()
        if (initSnap != null && initSnap.ok) {
            val (cleanData, initImg) = extractImage(initSnap.data)
            screenImage = initImg
            lastAlert = initSnap.alert
            observation = Observation(
                action = "read_screen",
                ok = true,
                data = cleanData,
                alert = initSnap.alert,
                fresh = true,
            )
            lastScreenFp = screenFingerprint(observation)
        }

        fun finalSpeech(text: String): String {
            val alert = lastAlert
            return if (alert != null && TruthGuard.claimsSuccess(text)) TruthGuard.honest(alert, persian) else text
        }

        while (iteration < maxIterations) {
            pauseCheck?.invoke()
            iteration++

            val request = PlanRequest(
                utterance = if (mode == "plan") utterance else "",
                mode = mode,
                locale = locale,
                iteration = iteration - 1,
                history = window(conversation, goalIndex),
                deviceState = runCatching { device.deviceState() }.getOrNull(),
                observation = observation,
                screenImage = screenImage,
                screenImageMime = if (screenImage != null) "image/jpeg" else null,
            )
            screenImage = null // never resend an old picture as if it were the current screen

            val response = try {
                planner.plan(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return RunResult(
                    reason = StopReason.FAILED,
                    speech = lastSpeech.ifBlank { "ارتباط با سرور برقرار نشد: ${e.message}" },
                    outcomes = outcomes.toList(),
                    iterations = iteration,
                )
            }

            val batch = response.steps.take(maxStepsPerPlan)
            val batchActs = batch.any { it.action != "finish" && ActionKinds.changesState(it.action) }
            val claimsEnd = response.done || batch.any { it.action == "finish" } || batch.isEmpty()
            // A "done" sentence planned together with the actions it describes
            // is a guess, not a fact: hold it until the screen proves it.
            val holdSpeech = batchActs && claimsEnd

            if (response.speech.isNotBlank() && !holdSpeech) {
                val text = if (claimsEnd && !response.needsUser) finalSpeech(response.speech) else response.speech
                lastSpeech = text
                ui.say(text)
                conversation += Turn("assistant", text)
            }

            if (response.needsUser) {
                return RunResult(StopReason.NEEDS_USER, lastSpeech, outcomes.toList(), iteration)
            }
            if (batch.isEmpty()) {
                return RunResult(StopReason.DONE, lastSpeech, outcomes.toList(), iteration, verified = modelSawFreshScreen)
            }

            // Execute this plan's steps, collecting observations.
            var pendingObservation: Observation? = null
            var askedUser = false
            var finished = false
            var prematureClaim: String? = null
            val iterationStart = outcomes.size
            var repeatedStop: RunResult? = null
            var lastFailed = false
            var batchNonPassiveCount = 0
            var lastNonPassiveStep: Step? = null

            for (step in batch) {
                if (step.action == "finish") {
                    val summary = step.str("summary") ?: response.speech
                    if (actedSinceLook) {
                        // v3.3: finish in the same batch as actions → verify first.
                        prematureClaim = summary.ifBlank { "done" }
                        break
                    }
                    val text = finalSpeech(summary.ifBlank { lastSpeech })
                    if (text.isNotBlank()) {
                        if (text != lastSpeech) ui.say(text)
                        lastSpeech = text
                    }
                    finished = true
                    break
                }

                if (step.action == "ask_user") {
                    val question = step.str("question") ?: "?"
                    val options = step.str("options")
                        ?.split(',')
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?: emptyList()
                    val answer = ui.askUser(question, options, step.bool("secret") == true)
                    if (answer == null) {
                        return RunResult(StopReason.CANCELLED, lastSpeech, outcomes.toList(), iteration)
                    }
                    conversation += Turn("user", answer)
                    pendingObservation = Observation("ask_user", true, data = answer)
                    askedUser = true
                    break
                }

                if (step.action == "pause_for_user") {
                    val reason = step.str("reason") ?: "ادامه با شماست."
                    ui.say(reason)
                    return RunResult(StopReason.NEEDS_USER, reason, outcomes.toList(), iteration, pausedForUser = true)
                }

                if (device.needsConfirmation(step)) {
                    val approved = device.confirm(step)
                    if (!approved) {
                        val skipped = StepOutcome(step, ok = false, error = "user_declined", skipped = true)
                        outcomes += skipped
                        ui.onStep(step, skipped)
                        pendingObservation = Observation(step.action, false, error = "user_declined")
                        break
                    }
                }

                pauseCheck?.invoke()
                if (ActionKinds.changesState(step.action)) {
                    batchNonPassiveCount++
                    lastNonPassiveStep = step
                }

                val raw = try {
                    device.execute(step)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    StepOutcome(step, ok = false, error = e.message ?: e::class.simpleName)
                }
                // v3.2: keep the step as planned (with params); executors often
                // answer with a placeholder Step("scroll").
                val outcome = raw.copy(step = step)
                outcomes += outcome
                ui.onStep(step, outcome)

                if (ActionKinds.changesState(step.action)) {
                    // Even a failed tap/type may have changed something (a dialog).
                    actedSinceLook = true
                    modelSawFreshScreen = false
                } else if (outcome.ok && (step.action == "read_screen" || step.action == "screenshot")) {
                    actedSinceLook = false
                    lastAlert = outcome.alert
                }

                if (!outcome.ok) {
                    lastFailed = true
                    val sig = TaskNote.signature(step)
                    if (sig == lastFailSig) sameFailures++ else { lastFailSig = sig; sameFailures = 1 }
                    if (sameFailures >= maxSameFailures) {
                        val what = TaskNote.spokenLabel(step, persian)
                        val msg = if (persian) {
                            "«$what» $sameFailures بار پشت سر هم امتحان شد و اثری نداشت، برای همین متوقف شدم."
                        } else {
                            "I tried “$what” $sameFailures times in a row and it had no effect, so I stopped."
                        }
                        repeatedStop = RunResult(StopReason.FAILED, msg, outcomes.toList(), iteration)
                        break
                    }
                    pendingObservation = Observation(
                        step.action, false,
                        error = outcome.error,
                        data = outcome.data?.takeIf { it != outcome.error },
                        alert = outcome.alert,
                    )
                    break
                }
                if (step.action !in passive) { lastFailSig = null; sameFailures = 0 }

                if (outcome.data != null) {
                    pendingObservation = Observation(step.action, true, data = outcome.data, alert = outcome.alert,
                        fresh = if (step.action == "read_screen" || step.action == "screenshot") true else null)
                } else if (pendingObservation == null || pendingObservation.action != step.action) {
                    pendingObservation = Observation(step.action, true)
                }
            }

            TaskNote.iterationTurn(outcomes.subList(iterationStart, outcomes.size).toList())
                ?.let { conversation += Turn("assistant", it) }

            repeatedStop?.let { return it }

            if (finished) {
                return RunResult(StopReason.DONE, lastSpeech, outcomes.toList(), iteration, verified = !actedSinceLook && modelSawFreshScreen)
            }

            // Only-looking steps (battery, read the screen) with done=true: nothing
            // changed, so the answer already given stands.
            if (response.done && !batchActs && !askedUser && !lastFailed && pendingObservation?.ok != false) {
                return RunResult(StopReason.DONE, lastSpeech, outcomes.toList(), iteration, verified = modelSawFreshScreen)
            }

            // v3.3: look at the screen after acting (or after a failure, so a
            // dialog that explains it is seen). Every next plan call carries a
            // screen read taken after the last action.
            var obs = pendingObservation
            if (actedSinceLook || lastFailed) {
                val screen = try { device.observeWithVision() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    StepOutcome(Step("read_screen"), false, error = e.message)
                }
                obs = mergeScreen(obs, screen)
                if (screen.ok) {
                    actedSinceLook = false
                    lastAlert = screen.alert
                }
            }
            // A screenshot travels as an image, not as 100 kB of base64 text.
            obs?.data?.let { d ->
                val (clean, img) = extractImage(d)
                if (img != null) {
                    screenImage = img
                    obs = obs!!.copy(data = clean)
                }
            }
            modelSawFreshScreen = obs?.fresh == true || (!batchActs && !lastFailed)

            val newFp = screenFingerprint(obs)
            val singleStep = if (batchNonPassiveCount == 1) lastNonPassiveStep else null
            if (singleStep != null && !lastFailed && obs?.ok == true && newFp != null) {
                val sig = TaskNote.signature(singleStep)
                if (lastScreenFp != null && newFp == lastScreenFp) {
                    sameNoChangeStreak = if (sig == lastSuccessSig) sameNoChangeStreak + 1 else 1
                    lastSuccessSig = sig
                    if (sameNoChangeStreak >= 3) {
                        val what = TaskNote.spokenLabel(singleStep, persian)
                        val msg = if (persian) {
                            "«$what» $sameNoChangeStreak بار انجام شد ولی صفحه تغییری نکرد، برای همین متوقف شدم."
                        } else {
                            "I tried “$what” $sameNoChangeStreak times and the screen didn't change, so I stopped."
                        }
                        return RunResult(StopReason.FAILED, msg, outcomes.toList(), iteration)
                    }
                } else {
                    sameNoChangeStreak = 0
                    lastSuccessSig = null
                }

                if (recentCycle.size >= 6) recentCycle.removeFirst()
                recentCycle.addLast(sig to newFp)
                if (recentCycle.size == 6) {
                    val c = recentCycle.toList()
                    val oscillating =
                        c[0].first != c[1].first &&
                        c[0] == c[2] && c[2] == c[4] &&
                        c[1] == c[3] && c[3] == c[5]
                    if (oscillating) {
                        val msg = if (persian) {
                            "بین دو صفحه گیر کردم و مدام برمی‌گردم عقب، برای همین متوقف شدم."
                        } else {
                            "I got stuck looping between two screens, so I stopped."
                        }
                        return RunResult(StopReason.FAILED, msg, outcomes.toList(), iteration)
                    }
                }
            }
            if (newFp != null) lastScreenFp = newFp

            if (prematureClaim != null || (response.done && batchActs)) {
                val claim = prematureClaim ?: response.speech
                conversation += Turn(
                    "assistant",
                    "[verify] I was about to say «${claim.take(160)}» but had not looked at the screen after acting. " +
                        "The fresh screen is in the observation. The whole task is: «${utterance.take(400)}». " +
                        "Call finish only if this screen proves EVERY part of it is done" +
                        (lastAlert?.let { "; the screen shows an alert «$it», so it is NOT done" } ?: "") +
                        ". Otherwise continue, or say plainly what is on screen.",
                )
            }

            observation = obs
            mode = "step"
            if (askedUser) continue
        }

        return RunResult(
            reason = StopReason.MAX_ITERATIONS,
            speech = lastSpeech.ifBlank { "به سقف مراحل رسیدم و کار تمام نشد." },
            outcomes = outcomes.toList(),
            iterations = iteration,
        )
    }

    private fun String.indexOfFirst(from: Int, pred: (Char) -> Boolean): Int {
        for (i in from until length) if (pred(this[i])) return i
        return length
    }

    private fun extractImage(raw: String?): Pair<String?, String?> {
        val d = raw ?: return null to null
        val i = d.indexOf("data:image/")
        if (i < 0) return d to null
        val comma = d.indexOf(",", i)
        if (comma <= 0) return d to null
        val end = d.indexOfFirst(comma + 1) { it.isWhitespace() }
        val img = d.substring(comma + 1, end).takeIf { it.length > 100 } ?: return d to null
        val clean = (d.substring(0, i) + "[screenshot of the current screen attached as image]" + d.substring(end)).trim()
        return clean to img
    }

    private fun screenFingerprint(obs: Observation?): String? {
        if (obs == null || obs.fresh != true) return null
        val raw = obs.data ?: return null
        val idx = raw.indexOf("SCREEN NOW")
        val body = if (idx >= 0) {
            val nl = raw.indexOf('\n', idx)
            if (nl >= 0) raw.substring(nl + 1) else ""
        } else raw
        val cleaned = body.replace("[screenshot of the current screen attached as image]", "").trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    /** The last step's result plus the screen as it is now. */
    private fun mergeScreen(last: Observation?, screen: StepOutcome): Observation {
        val head = last?.let { o ->
            buildString {
                append("Last step ").append(o.action).append(": ").append(if (o.ok) "OK" else "FAILED")
                o.error?.let { append(" — ").append(it) }
                o.data?.takeIf { it.length < 2000 }?.let { append("\n").append(it) }
            }
        }
        val body = if (screen.ok) "SCREEN NOW (read after the last action):\n" + (screen.data ?: "")
        else "SCREEN NOW: could not be read (" + (screen.error ?: "unknown") + ")"
        return Observation(
            action = last?.action ?: "read_screen",
            ok = last?.ok ?: screen.ok,
            error = last?.error,
            data = listOfNotNull(head, body).joinToString("\n\n"),
            alert = screen.alert ?: last?.alert,
            fresh = screen.ok,
        )
    }

    /**
     * v3.2: the history window for /api/plan (server keeps 12 turns). The
     * task's goal turn is pinned so long runs do not forget what they are for
     * (in step mode the goal travels only in the history).
     */
    private fun window(conversation: List<Turn>, goalIndex: Int, max: Int = 12): List<Turn> {
        if (conversation.size <= max) return conversation.toList()
        val tail = conversation.takeLast(max - 1)
        return if (goalIndex >= conversation.size - (max - 1)) conversation.takeLast(max)
        else listOf(conversation[goalIndex]) + tail
    }
}
