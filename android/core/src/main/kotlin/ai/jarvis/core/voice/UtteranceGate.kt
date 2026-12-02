package ai.jarvis.core.voice

/** Blocks incomplete filler fragments before calling the model (#3). */
object UtteranceGate {
    private val FILLERS = setOf(
        "وای", "اوه", "آه", "اه", "خب", "ببین", "ببینم", "ام", "امم", "یه", "یک", "ی",
        "بچه", "ها", "بچه‌ها", "چیز", "چیزه", "بعد", "حالا", "پس", "ولی",
        "آره", "اره", "نه", "باشه", "اوکی", "ok", "okay", "uh", "um", "well", "hey", "oh", "hmm",
    )
    private val GREETINGS = setOf("سلام", "درود", "hi", "hello")
    private val COMMAND_PHRASES = listOf(
        "باز کن", "بزن", "برو", "بفرست", "بگیر", "ببند", "اسکرول", "بخون", "بگو", "بنویس",
        "تایپ کن", "پاک کن", "نصب کن", "جستجو کن", "بیدارم کن", "تنظیم کن", "زنگ بزن",
        "خاموش کن", "روشن کن", "چک کن", "نگاه کن", "بیا", "برگرد", "بگرد",
        "open", "tap", "click", "go", "send", "close", "scroll", "search", "call", "set", "play", "read", "type", "check",
    )

    fun isActionable(text: String, awaitingReply: Boolean = false): Boolean {
        val n = VoiceIntents.normalize(text)
        if (n.isEmpty()) return false
        if (awaitingReply) return true
        if (n in GREETINGS) return true
        val padded = " $n "
        if (COMMAND_PHRASES.any { padded.contains(" $it ") }) return true
        val meaningful = n.split(' ').filter { it.length >= 2 && it !in FILLERS }
        return meaningful.size >= 2
    }
}
