package ai.jarvis.core

import kotlinx.serialization.json.JsonPrimitive

/**
 * v3.2: compact, model-readable notes about what a phone task actually did.
 *
 * v3.1 kept only the spoken words in the conversation history, so after a task
 * the chat model had no idea which steps ran or failed ("did you have trouble
 * scrolling?" → no memory). These notes go into the history as assistant
 * turns (the server accepts only user/assistant roles, 2000 chars each), so
 * the next /api/converse and /api/plan calls know what happened.
 */
object TaskNote {

    const val MAX_NOTE_CHARS = 400
    const val MAX_STEP_TURN_CHARS = 700

    private val keyParams = listOf("app", "direction", "text", "url", "contact", "number", "package", "query", "key")

    /** "scroll(down)", "open_app(Settings)", "back". */
    fun label(step: Step): String {
        val p = keyParams.firstNotNullOfOrNull { k -> step.str(k)?.trim()?.takeIf { it.isNotEmpty() } }
        return if (p == null) step.action else "${step.action}(${p.replace('\n', ' ').take(24)})"
    }

    /** Short failure reason for the summary note. */
    fun shortReason(error: String?): String? {
        val e = error?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (e.contains("no effect", ignoreCase = true)) return "no effect"
        if (e == "user_declined") return "declined"
        return e.replace('\n', ' ').take(40)
    }

    /** Stable identity of an action + params, for spotting the same step repeated. */
    fun signature(step: Step): String =
        step.action + step.params.toSortedMap().entries.joinToString(",", "(", ")") { (k, v) ->
            "$k=" + ((v as? JsonPrimitive)?.content ?: v.toString())
        }

    private fun status(o: StepOutcome): String = when {
        o.skipped -> "SKIPPED"
        o.ok -> "ok"
        else -> "FAILED" + (shortReason(o.error)?.let { " ($it)" } ?: "")
    }

    private fun ending(reason: StopReason?, pausedForUser: Boolean): String = when (reason) {
        null, StopReason.CANCELLED -> "[ABANDONED] stopped by user"
        StopReason.DONE -> "done"
        StopReason.NEEDS_USER -> if (pausedForUser) "handed to user" else "waiting for user"
        StopReason.MAX_ITERATIONS -> "step limit reached"
        StopReason.FAILED -> "failed"
    }

    /**
     * "[task: <goal>] steps: open_app(Settings) ok; scroll(down) FAILED (no effect) x3; [ABANDONED] stopped by user"
     * Consecutive identical steps are folded into "xN"; the middle is elided to
     * stay within [maxChars]. [reason] null means the user cancelled it.
     */
    fun format(
        goal: String,
        outcomes: List<StepOutcome>,
        reason: StopReason?,
        pausedForUser: Boolean = false,
        maxChars: Int = MAX_NOTE_CHARS,
    ): String {
        val groups = mutableListOf<Pair<String, Int>>()
        for (o in outcomes) {
            val item = "${label(o.step)} ${status(o)}"
            if (groups.isNotEmpty() && groups.last().first == item) {
                groups[groups.size - 1] = item to groups.last().second + 1
            } else groups += item to 1
        }
        val parts = groups.map { (s, n) -> if (n > 1) "$s x$n" else s }.toMutableList()
        val head = "[task: ${goal.replace('\n', ' ').trim().take(80)}] steps: "
        val tail = ending(reason, pausedForUser)
        fun render(p: List<String>) = head + (if (p.isEmpty()) "none" else p.joinToString("; ")) + "; " + tail
        var shown: List<String> = parts
        if (render(shown).length > maxChars && parts.size > 2) {
            // Keep the first step and as many of the last ones as fit.
            var rest = parts.drop(1)
            while (rest.size > 1 && render(listOf(parts.first(), "…") + rest).length > maxChars) rest = rest.drop(1)
            shown = listOf(parts.first(), "…") + rest
        }
        val out = render(shown)
        return if (out.length <= maxChars) out else out.take(maxChars - 1) + "…"
    }

    fun format(goal: String, result: RunResult, maxChars: Int = MAX_NOTE_CHARS): String =
        format(goal, result.outcomes, result.reason, result.pausedForUser, maxChars)

    /**
     * One plan iteration's executed steps, as an assistant turn for the next
     * /api/plan call: "[device] scroll(down): FAILED — scroll had no effect …; read_screen: ok".
     */
    fun iterationTurn(outcomes: List<StepOutcome>, maxChars: Int = MAX_STEP_TURN_CHARS): String? {
        if (outcomes.isEmpty()) return null
        val body = outcomes.joinToString("; ") { o ->
            val st = when {
                o.skipped -> "SKIPPED (${o.error ?: "skipped"})"
                o.ok -> "ok" + (o.data?.takeIf { it.length <= 60 && !it.contains('\n') }?.let { " — $it" } ?: "")
                else -> "FAILED — " + (o.error ?: "unknown error").replace('\n', ' ').take(120)
            }
            "${label(o.step)}: $st"
        }
        val out = "[device] $body"
        return if (out.length <= maxChars) out else out.take(maxChars - 1) + "…"
    }

    /** Human label for the repeated-step stop message. */
    fun spokenLabel(step: Step, persian: Boolean): String {
        val dir = step.str("direction")
        if (persian) {
            return when (step.action) {
                "scroll" -> "اسکرول " + when (dir) {
                    "up" -> "به بالا"; "left" -> "به چپ"; "right" -> "به راست"; else -> "به پایین"
                }
                "tap_text" -> "زدن «${step.str("text") ?: ""}»"
                "type_text" -> "تایپ کردن"
                "open_app" -> "باز کردن ${step.str("app") ?: "برنامه"}"
                "swipe" -> "کشیدن صفحه"
                "back" -> "برگشت"
                else -> step.action.replace('_', ' ')
            }
        }
        return label(step).replace('_', ' ')
    }
}
