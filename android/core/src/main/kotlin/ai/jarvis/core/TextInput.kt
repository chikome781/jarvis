package ai.jarvis.core

/**
 * v3.3 — pure decisions behind typing, submitting, clearing and tapping by
 * label. The accessibility code (ScreenController / AccessibilityBridge) copies
 * nodes into [UiNode] and asks these functions, so the logic is tested on the
 * JVM with the exact cases seen on the Galaxy A15.
 */
object Digits {
    /** ۰-۹ (Persian) and ٠-٩ (Arabic-Indic) → 0-9. Everything else unchanged. */
    fun toAscii(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(
                when (c) {
                    in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                    in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                    else -> c
                },
            )
        }
        return sb.toString()
    }

    /** A phone number as the dialer/SMS apps accept it: ASCII digits, no spaces/dashes. */
    fun phone(s: String): String {
        val a = toAscii(s).trim()
        val looksLikeNumber = a.isNotEmpty() && a.all { it.isDigit() || it in "+-() " }
        return if (looksLikeNumber) a.filter { it.isDigit() || it == '+' } else a
    }

    fun hasNonAsciiDigits(s: String) = s.any { it in '\u06F0'..'\u06F9' || it in '\u0660'..'\u0669' }
}

object FieldKind {
    // android.text.InputType
    private const val TYPE_MASK_CLASS = 0x0f
    private const val TYPE_CLASS_NUMBER = 2
    private const val TYPE_CLASS_PHONE = 3

    private val numericWords = Regex(
        "phone|number|recipient|\\bto\\b|mobile|tel|digits|شماره|گیرنده|موبایل|تلفن|به:",
        RegexOption.IGNORE_CASE,
    )

    /** True when digits typed here must be ASCII (phone / number / recipient fields). */
    fun isNumeric(inputType: Int, hint: String?, text: String?, resId: String?, desc: String? = null): Boolean {
        val cls = inputType and TYPE_MASK_CLASS
        if (cls == TYPE_CLASS_NUMBER || cls == TYPE_CLASS_PHONE) return true
        val id = resId?.substringAfterLast('/')?.replace('_', ' ')
        return listOfNotNull(hint, id, desc, text?.takeIf { it.length < 40 }).any { numericWords.containsMatchIn(it) }
    }

    /**
     * What to type: Persian/Arabic digits become ASCII in numeric fields, and
     * also when the whole text is a phone number (any field: Samsung's
     * recipient box is a plain text field that rejects «۰۹۳۷…»).
     */
    fun textFor(text: String, numericField: Boolean): String {
        if (!Digits.hasNonAsciiDigits(text)) return text
        if (numericField) return Digits.toAscii(text)
        val ascii = Digits.toAscii(text).trim()
        return if (ascii.isNotEmpty() && ascii.all { it.isDigit() || it in "+-() " }) ascii else text
    }

    private val recipientAlias = Regex("recipient|\bto\b|گیرنده|شماره|مخاطب|به:", RegexOption.IGNORE_CASE)
    private val messageAlias = Regex("message|body|compose|sms|متن|پیام", RegexOption.IGNORE_CASE)
    private val searchAlias = Regex("search|query|find|جستجو", RegexOption.IGNORE_CASE)

    /** True when this field matches a requested [target] label (e.g. "Recipient", "Message", "Search"). */
    fun matchesTarget(target: String, hint: String?, text: String?, resId: String?, desc: String?): Boolean {
        val t = LabelMatch.norm(target)
        if (t.isEmpty()) return false
        val id = resId?.substringAfterLast('/')?.replace('_', ' ')
        val candidates = listOfNotNull(hint, desc, id, text?.takeIf { it.length < 60 })
        for (needle in LabelMatch.alternatives(target)) {
            if (candidates.any { LabelMatch.score(it, needle) > 0 }) return true
        }
        if (recipientAlias.containsMatchIn(t) && candidates.any { recipientAlias.containsMatchIn(it) }) return true
        if (messageAlias.containsMatchIn(t) && candidates.any { messageAlias.containsMatchIn(it) }) return true
        if (searchAlias.containsMatchIn(t) && candidates.any { searchAlias.containsMatchIn(it) }) return true
        return false
    }
}

object LabelMatch {
    /** Arabic/Persian letter variants and hamza/diacritics folded, lowercase, trimmed. */
    fun norm(s: String): String = Digits.toAscii(s)
        .replace('ي', 'ی').replace('ى', 'ی').replace('ك', 'ک')
        .replace("أ", "ا").replace("إ", "ا").replace("آ", "ا").replace("ٔ", "")
        .replace(Regex("[\\u064B-\\u0652\\u200C\\u200F\\u200E]"), "")
        .lowercase().trim()

    /** 3 exact, 2 starts-with, 1 contains, 0 no match. */
    fun score(label: String?, needle: String): Int {
        val l = norm(label ?: return 0)
        val n = norm(needle)
        if (l.isEmpty() || n.isEmpty()) return 0
        return when {
            l == n -> 3
            l.startsWith(n) -> 2
            l.contains(n) -> 1
            else -> 0
        }
    }

    /** Synonyms so «OK» finds «تأیید» and vice versa on dialogs. */
    private val synonyms = listOf(
        setOf("ok", "okay", "تایید", "باشه", "قبول"),
        setOf("cancel", "لغو", "انصراف"),
        setOf("send", "ارسال", "بفرست"),
        setOf("search", "جستجو", "جست و جو"),
        setOf("delete", "remove", "حذف", "پاک کردن"),
    )

    fun alternatives(needle: String): List<String> {
        val n = norm(needle)
        return listOf(needle) + (synonyms.firstOrNull { n in it }?.filter { it != n } ?: emptyList())
    }
}

object SubmitTargets {
    private val submitWords = Regex(
        "^(search|send|go|done|enter|submit|ok|جستجو|جست و جو|ارسال|بفرست|برو|تایید|تأیید|انجام شد)$|search|send|ارسال|جستجو",
        RegexOption.IGNORE_CASE,
    )

    fun isSubmitLabel(label: String?, resId: String?): Boolean {
        val l = label?.let { LabelMatch.norm(it) } ?: ""
        val id = resId?.substringAfterLast('/')?.lowercase() ?: ""
        return (l.isNotEmpty() && submitWords.containsMatchIn(l)) ||
            id.contains("send") || id.contains("search_button") || id.contains("submit") || id == "search_go_btn"
    }

    /**
     * The best clickable submit/search/send button near the field box
     * (closest centre, same row preferred). Returns the index in [nodes] or null.
     */
    fun pick(nodes: List<UiNode>, field: UiNode): Int? {
        val fy = (field.t + field.b) / 2
        val fx = (field.l + field.r) / 2
        var best: Int? = null
        var bestD = Long.MAX_VALUE
        nodes.forEachIndexed { i, n ->
            if (!n.clickable || !n.enabled || n.editable) return@forEachIndexed
            if (!isSubmitLabel(n.desc ?: n.text, n.resId)) return@forEachIndexed
            val cy = (n.t + n.b) / 2
            val cx = (n.l + n.r) / 2
            val id = n.resId?.substringAfterLast('/')?.lowercase() ?: ""
            val explicitSubmitId = id.contains("send") || id.contains("submit") || id == "search_go_btn"
            if (!explicitSubmitId && kotlin.math.abs(cy - fy) > 350) return@forEachIndexed
            val sameRow = cy in (field.t - 40)..(field.b + 40)
            val d = (cx - fx).toLong() * (cx - fx) + (cy - fy).toLong() * (cy - fy) * 4 + if (sameRow) 0 else 4_000_000L
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    private val enterKey = Regex("^(enter|search|go|send|done|next|return|جستجو|ارسال|برو|انجام شد|بعدی|↵|⏎)$", RegexOption.IGNORE_CASE)

    /** The Enter/Search/Go key among the keyboard window's nodes, or null. */
    fun pickImeEnter(keys: List<UiNode>): Int? =
        keys.indexOfFirst { k -> listOfNotNull(k.desc, k.text).any { enterKey.matches(LabelMatch.norm(it)) } }.takeIf { it >= 0 }
}

object FieldClear {
    /** Removal buttons for chips: «x», «Remove», «حذف»... */
    private val removeWords = Regex("^(x|×|✕|remove.*|delete.*|clear.*|حذف.*|پاک.*)$", RegexOption.IGNORE_CASE)

    fun isRemoveButton(n: UiNode): Boolean =
        n.clickable && listOfNotNull(n.desc, n.text).any { removeWords.matches(LabelMatch.norm(it)) } ||
            (n.clickable && n.resId?.substringAfterLast('/')?.let { it.contains("remove") || it.contains("delete") || it.contains("clear") } == true)

    /**
     * Chips (recipients) still in the field's container: labelled, non-editable
     * nodes that sit on the field's rows and are not its hint or a remove button.
     */
    fun chips(container: List<UiNode>, field: UiNode): List<String> = container
        .filter { !it.editable && it.label != null && it !== field && !isRemoveButton(it) }
        .filter { (it.t + it.b) / 2 in (field.t - 60)..(field.b + 60) }
        .filter { it.label != field.hint && !it.label!!.matches(Regex("(?i)^(to|به|گیرنده)[: ]*$")) }
        .filter { it.clickable || it.className?.contains("Chip") == true }
        .mapNotNull { it.label }

    /** Empty means no text (a shown hint is not text) and no chips left. */
    fun isEmpty(text: String?, hint: String?, chipsLeft: List<String>): Boolean {
        val t = text?.trim().orEmpty()
        return (t.isEmpty() || t == hint?.trim()) && chipsLeft.isEmpty()
    }

    /** True when the field now holds [wanted] (hint ignored; digits compared ASCII-folded). */
    fun holds(text: String?, wanted: String): Boolean =
        LabelMatch.norm(text ?: "").replace(" ", "").contains(LabelMatch.norm(wanted).replace(" ", ""))
}
