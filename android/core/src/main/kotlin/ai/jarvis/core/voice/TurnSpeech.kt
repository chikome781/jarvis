package ai.jarvis.core.voice

import ai.jarvis.core.ConverseResponse
import ai.jarvis.core.RunResult
import ai.jarvis.core.StopReason
import kotlin.math.max

/** Single source of truth for what Jarvis displays/speaks in BOTH chat and voice. */
object TurnSpeech {

    data class Decision(val speak: Boolean, val text: String, val error: Boolean = false)
    enum class BargeInAction { STOP_VOICE, NONE }

    object BargeInPolicy {
        fun onSpeechOnset(bargeInEnabled: Boolean, @Suppress("UNUSED_PARAMETER") stopListen: Boolean): BargeInAction =
            if (bargeInEnabled) BargeInAction.STOP_VOICE else BargeInAction.NONE
    }

    fun decide(
        resp: ConverseResponse?,
        result: RunResult? = null,
        lastLine: String? = null,
        userText: String = "",
        taskActive: Boolean = false,
        persian: Boolean = true,
    ): Decision {
        if (result == null && userText.isNotBlank() && VoiceIntents.isWakeName(userText)) {
            if (taskActive) return Decision(false, "")
            val reply = if (persian) "بله؟" else "Yes?"
            return if (dedupeAgainstLast(reply, lastLine)) Decision(false, "") else Decision(true, reply)
        }
        if (result == null && resp != null) {
            if (resp.isTask) return Decision(false, "")
            val raw = resp.replyText.trim()
            return if (raw.isEmpty() || dedupeAgainstLast(raw, lastLine)) Decision(false, "") else Decision(true, raw)
        }
        if (result == null || result.reason == StopReason.CANCELLED) return Decision(false, "")
        val speech = result.speech.trim()
        val candidate = when (result.reason) {
            StopReason.DONE -> if (isGenericDone(speech)) "" else speech
            StopReason.NEEDS_USER -> speech.ifBlank { if (persian) "ادامه‌اش با خودته." else "You take it from here." }
            StopReason.MAX_ITERATIONS -> if (persian) "به سقف مراحل رسیدم و کار کامل نشد." else "I hit the step limit before finishing."
            StopReason.FAILED -> speech.ifBlank { if (persian) "نشد، یه مشکلی پیش اومد." else "That didn't work." }
            StopReason.CANCELLED -> ""
        }
        if (candidate.isBlank() || dedupeAgainstLast(candidate, lastLine)) return Decision(false, "")
        return Decision(true, candidate, error = result.reason == StopReason.FAILED)
    }

    fun isGenericDone(text: String): Boolean {
        val n = VoiceIntents.normalize(text)
        if (n.isEmpty()) return true
        if (n in setOf("انجام شد", "کار انجام شد", "تمام شد", "تمام", "باشه", "done", "completed", "ok", "okay")) return true
        val hasDigits = Regex("[0-9۰-۹]").containsMatchIn(n)
        return n.startsWith("انجام شد") && n.length <= 100 && !hasDigits
    }

    fun dedupeAgainstLast(reply: String, lastAssistantLine: String?): Boolean {
        if (reply.isBlank() || lastAssistantLine.isNullOrBlank()) return false
        return similarity(reply, lastAssistantLine) > 0.80
    }

    fun similarity(a: String, b: String): Double {
        val na = VoiceIntents.normalize(a)
        val nb = VoiceIntents.normalize(b)
        if (na.isEmpty() && nb.isEmpty()) return 1.0
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val dp = IntArray(nb.length + 1) { it }
        for (i in 1..na.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..nb.length) {
                val cur = dp[j]
                dp[j] = if (na[i - 1] == nb[j - 1]) prev else 1 + minOf(prev, dp[j], dp[j - 1])
                prev = cur
            }
        }
        return 1.0 - dp[nb.length].toDouble() / max(na.length, nb.length)
    }
}
