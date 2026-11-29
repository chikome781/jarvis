package ai.jarvis.core

/**
 * v3.3 — the screen as plain data, and the text the model reads.
 *
 * v3.2 rendered only `rootInActiveWindow`. One UI shows "Can't add recipient /
 * Their phone number isn't valid." in a separate dialog window, and toasts /
 * snackbars never reach the active window's tree, so the model never saw the
 * error and happily said «ارسال شد». Now the accessibility service copies
 * EVERY window (getWindows()) into these classes and [ScreenRenderer] turns
 * them into the observation text, topmost window first, with an `ALERT:` line
 * when an error dialog / toast / snackbar is on screen. Pure Kotlin, so the
 * exact Samsung case is unit tested (ScreenRendererTest).
 */
data class UiNode(
    val text: String? = null,
    val desc: String? = null,
    val hint: String? = null,
    val resId: String? = null,
    val className: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val visible: Boolean = true,
    val l: Int = 0, val t: Int = 0, val r: Int = 0, val b: Int = 0,
    val children: List<UiNode> = emptyList(),
) {
    val label: String? get() =
        text?.trim()?.takeIf { it.isNotEmpty() } ?: desc?.trim()?.takeIf { it.isNotEmpty() } ?: hint?.trim()?.takeIf { it.isNotEmpty() }

    val role: String get() = when {
        editable -> "input"
        className?.contains("Button") == true -> "button"
        clickable -> "clickable"
        scrollable -> "scroll"
        className?.contains("Image") == true -> "image"
        else -> "text"
    }

    fun walk(visit: (UiNode) -> Unit) { visit(this); children.forEach { it.walk(visit) } }
}

data class UiWindow(
    /** APPLICATION, SYSTEM, INPUT_METHOD, ACCESSIBILITY_OVERLAY, SPLIT_SCREEN_DIVIDER, MAGNIFICATION_OVERLAY. */
    val type: String = "APPLICATION",
    val title: String? = null,
    val pkg: String? = null,
    val active: Boolean = false,
    val focused: Boolean = false,
    val layer: Int = 0,
    val l: Int = 0, val t: Int = 0, val r: Int = 0, val b: Int = 0,
    val root: UiNode? = null,
)

object ScreenRenderer {

    data class Rendered(val text: String, val alert: String?)

    private val errorWords = Regex(
        "can'?t|cannot|couldn'?t|isn'?t valid|not valid|invalid|error|failed|unable|not sent|try again|" +
            "نامعتبر|معتبر نیست|خطا|ناموفق|نمی‌توان|نمیتوان|ارسال نشد|امکان .*نیست|دوباره تلاش",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Is [w] an alert-like window: a dialog/popup on top of the app (AlertDialog
     * ids, a Dialog class, or a small window with a few buttons), not the
     * keyboard and not Jarvis's own overlay.
     */
    fun isDialog(w: UiWindow, screenW: Int, screenH: Int): Boolean {
        if (w.type == "INPUT_METHOD" || w.root == null) return false
        val ids = mutableSetOf<String>()
        var dialogClass = false
        var nodes = 0
        var clickables = 0
        w.root.walk {
            nodes++
            if (it.clickable) clickables++
            it.resId?.substringAfterLast('/')?.let { id -> ids += id }
            if (it.className?.contains("Dialog") == true) dialogClass = true
        }
        val dialogIds = "alertTitle" in ids || "parentPanel" in ids ||
            ("message" in ids && ids.any { it == "button1" || it == "button2" || it == "button3" })
        val area = (w.r - w.l).toLong() * (w.b - w.t)
        val full = screenW.toLong() * screenH
        val small = full > 0 && area in 1 until (full * 0.8).toLong() && w.t > 0 && w.b <= screenH
        val popup = small && w.type in setOf("APPLICATION", "SYSTEM") && clickables in 1..6 && nodes < 60
        return dialogIds || dialogClass || popup
    }

    /** Texts that make up an alert: the non-button labels of the window. */
    private fun alertText(w: UiWindow): String? {
        val parts = mutableListOf<String>()
        w.root?.walk { n ->
            val lab = (n.text ?: n.desc)?.trim()?.takeIf { it.isNotEmpty() } ?: return@walk
            if (n.clickable || n.role == "button" || n.editable) return@walk
            if (lab !in parts) parts += lab
        }
        return parts.joinToString(" / ").take(240).takeIf { it.isNotBlank() }
    }

    /**
     * @param ownPackage  Jarvis's own package: its overlay is not part of the screen.
     * @param toast       a toast seen in the last few seconds (accessibility event), if any.
     */
    fun render(
        windows: List<UiWindow>,
        screenW: Int,
        screenH: Int,
        ownPackage: String? = null,
        toast: String? = null,
        maxNodes: Int = 140,
    ): Rendered {
        val shown = windows
            .filter { it.root != null && it.pkg != ownPackage && it.type != "ACCESSIBILITY_OVERLAY" }
            .sortedByDescending { it.layer }
        val sb = StringBuilder()
        val main = shown.firstOrNull { it.active } ?: shown.firstOrNull { it.type == "APPLICATION" } ?: shown.firstOrNull()
        sb.append("APP: ").append(main?.pkg ?: "?").append('\n')
        sb.append("SCREEN: ").append(screenW).append('x').append(screenH).append('\n')

        var alert: String? = null
        val counter = intArrayOf(0)
        for (w in shown) {
            if (w.type == "INPUT_METHOD") { sb.append("KEYBOARD: open\n"); continue }
            val dialog = isDialog(w, screenW, screenH)
            if (dialog && alert == null) alert = alertText(w)
            val kind = when {
                dialog -> "DIALOG (on top — answer it before anything else)"
                w.type == "SYSTEM" -> "SYSTEM"
                else -> "WINDOW"
            }
            if (shown.size > 1 || dialog) {
                sb.append("--- ").append(kind)
                w.title?.takeIf { it.isNotBlank() }?.let { sb.append(" \"").append(it.take(60)).append('"') }
                w.pkg?.let { sb.append(" pkg=").append(it) }
                sb.append(" ---\n")
            }
            renderNode(w.root!!, sb, counter, maxNodes, 0)
        }
        // A snackbar or error text inside the app window counts too.
        if (alert == null) {
            for (w in shown) w.root?.walk { n ->
                if (alert != null) return@walk
                val lab = n.label ?: return@walk
                if (n.resId?.endsWith("snackbar_text") == true || (!n.clickable && !n.editable && errorWords.containsMatchIn(lab) && lab.length < 200)) {
                    if (n.resId?.endsWith("snackbar_text") == true || isLikelyMessage(lab)) alert = lab
                }
            }
        }
        if (toast != null && toast.isNotBlank()) {
            sb.append("TOAST: \"").append(toast.take(200)).append("\"\n")
            if (alert == null) alert = toast.take(200)
        }
        if (counter[0] >= maxNodes) sb.append("... (truncated at $maxNodes elements)\n")
        val text = if (alert != null) "ALERT: \"$alert\"\n$sb" else sb.toString()
        return Rendered(text, alert)
    }

    /** Error words in a sentence-like label (not a single word button / app name). */
    private fun isLikelyMessage(s: String): Boolean = s.contains(' ') && errorWords.containsMatchIn(s)

    private fun renderNode(node: UiNode, sb: StringBuilder, counter: IntArray, maxNodes: Int, depth: Int) {
        if (counter[0] >= maxNodes || depth > 40) return
        val label = node.label
        val interesting = node.visible && (label != null || node.clickable || node.editable || node.scrollable || node.checkable)
        if (interesting && node.r - node.l > 0 && node.b - node.t > 0) {
            sb.append('[').append(counter[0]).append("] ").append(node.role).append(' ')
            if (label != null) sb.append('"').append(label.replace('\n', ' ').take(120)).append("\" ")
            node.resId?.let { sb.append("id=").append(it.substringAfterLast('/')).append(' ') }
            sb.append("bounds=[").append(node.l).append(',').append(node.t).append("][").append(node.r).append(',').append(node.b).append("] ")
            val flags = buildString {
                if (node.clickable) append('C')
                if (node.editable) append('E')
                if (node.scrollable) append('S')
                if (node.checkable && node.checked) append('K')
                if (!node.enabled) append('D')
            }
            if (flags.isNotEmpty()) sb.append(flags)
            sb.append('\n')
            counter[0]++
        }
        for (c in node.children) renderNode(c, sb, counter, maxNodes, depth + 1)
    }
}
