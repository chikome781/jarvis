package ai.jarvis.core.voice

/**
 * Small, deterministic phrase rules for the hands-free conversation. They run
 * on the phone before (or instead of) a network call, so "خدافظ" and "وایسا"
 * work instantly and even when the server is slow.
 */
object VoiceIntents {

    /** Arabic-script variants and punctuation collapsed, so matching is robust. */
    fun normalize(text: String): String = text
        .replace('ي', 'ی').replace('ك', 'ک').replace('ى', 'ی')
        .replace("\u200c", " ") // ZWNJ
        .replace(Regex("[،,.!؟?؛:«»\"'()\\-]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .lowercase()

    private val GOODBYE = listOf(
        "خدافظ", "خداحافظ", "خدا حافظ", "خدانگهدار", "خداحافظی", "خدافس",
        "بای", "بای بای", "شب بخیر", "شب به خیر", "کاری ندارم", "دیگه کاری ندارم",
        "مرسی کافیه", "ممنون کافیه", "bye", "goodbye", "good night",
    )
    private val MESSAGE_VERBS = listOf("بگو", "بنویس", "بفرست", "پیام", "send", "tell", "text")

    /** True for a short utterance that ends the conversation ("باشه خدافظ"). */
    fun isGoodbye(text: String): Boolean {
        val n = normalize(text)
        if (n.isEmpty()) return false
        val words = n.split(' ')
        if (words.size > 4) return false
        if (MESSAGE_VERBS.any { n.contains(it) }) return false
        val padded = " $n "
        return GOODBYE.any { padded.contains(" $it ") }
    }

    private val STOP = listOf(
        "بسه", "بس کن", "وایسا", "وایستا", "صبر کن", "دست نگه دار", "متوقف شو", "متوقف کن",
        "توقف", "نکن", "ولش کن", "کنسل", "لغو کن", "استاپ", "stop", "cancel",
    )

    /** True when the user wants the running task to stop right now. */
    fun isStop(text: String): Boolean {
        val n = normalize(text)
        if (n.isEmpty()) return false
        val padded = " $n "
        return STOP.any { padded.contains(" $it ") }
    }

    private val YES = listOf("آره", "اره", "بله", "آری", "باشه", "اوکی", "ok", "okay", "yes", "تایید", "تأیید", "انجام بده", "بزن", "حتما", "حتماً", "بفرست", "برو")
    private val NO = listOf("نه", "نخیر", "نمی خوام", "نمیخوام", "لغو", "no", "کنسل", "نکن", "نفرست", "بیخیال")

    /** true = yes, false = no, null = unclear. "No" wins when both appear. */
    fun yesNo(text: String): Boolean? {
        val padded = " ${normalize(text)} "
        if (NO.any { padded.contains(" $it ") }) return false
        if (YES.any { padded.contains(" $it ") }) return true
        return null
    }

    private val WAKE_NAMES = setOf("جارویس", "jarvis")
    private val WAKE_PREFIXES = setOf("ای", "هی", "آهای", "الو", "جانم", "hey", "hi", "ok", "okay")

    /** True when the utterance is just calling Jarvis by name (<= 2 words). */
    fun isWakeName(text: String): Boolean {
        val n = normalize(text)
        if (n.isEmpty()) return false
        val words = n.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 2) return false
        return words.any { it in WAKE_NAMES } && words.all { it in WAKE_NAMES || it in WAKE_PREFIXES }
    }
}
