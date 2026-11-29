package ai.jarvis.app.access

import ai.jarvis.app.exec.ScrollGeometry
import ai.jarvis.app.exec.ScrollGeometry.Axis
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The accessibility service: the phone's eyes and hands.
 *
 * It does two things:
 *   1. exposes the current screen as a compact, model-friendly text tree
 *      (read_screen) — this is what makes the assistant able to *see*;
 *   2. performs taps, swipes, typing and scrolling on request.
 *
 * Design notes that matter:
 *   - The tree is pruned hard. A raw Android tree is thousands of nodes and
 *     would blow the model's context. We keep only nodes that are visible,
 *     clickable, editable, or carry text, and we cap the total.
 *   - The primary handle is the label (tap_text), because indices shift.
 *   - Nothing here decides *what* to do. It only executes. The brain is on the
 *     server.
 */
class AccessibilityBridge : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPES_ALL_MASK
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.flags = info.flags or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        info.notificationTimeout = 50
        serviceInfo = info

        instance = this
        connected.value = true
        runCatching { ai.jarvis.app.ui.SetupStatus.refresh(this) }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        connected.value = false
        instance = null
        runCatching { ai.jarvis.app.ui.SetupStatus.refresh(this) }
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == packageName) return
        // v3.3: toasts never appear in any window tree; remember them briefly
        // so the next screen read can report "Message not sent" etc.
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
            event.className?.toString()?.contains("Toast") == true
        ) {
            val t = event.text?.joinToString(" ")?.trim()
            if (!t.isNullOrEmpty()) { lastToast = t; lastToastAt = android.os.SystemClock.elapsedRealtime() }
            return
        }
        // A dialog window opening: remember its text in case its window is not
        // listed by getWindows() on this One UI build.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.className?.toString()?.contains("Dialog") == true
        ) {
            val t = event.text?.joinToString(" / ")?.trim()
            if (!t.isNullOrEmpty()) { lastDialog = t; lastDialogAt = android.os.SystemClock.elapsedRealtime() }
        }
        lastForeground.value = pkg
    }

    @Volatile private var lastToast: String? = null
    @Volatile private var lastToastAt = 0L
    @Volatile private var lastDialog: String? = null
    @Volatile private var lastDialogAt = 0L

    private fun recentToast(): String? =
        lastToast?.takeIf { android.os.SystemClock.elapsedRealtime() - lastToastAt < 4_000 }

    override fun onInterrupt() { /* nothing to interrupt */ }

    override fun onDestroy() {
        connected.value = false
        instance = null
        runCatching { ai.jarvis.app.ui.SetupStatus.refresh(this) }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ eyes

    /**
     * Renders the current screen as text.
     *
     * Format, one line per element:
     *   [i] <role> "label" id=viewId bounds=[l,t][r,b] flags
     *
     * `flags` is a compact set: C=clickable, E=editable, S=scrollable,
     * K=checked, D=disabled.
     */
    fun readScreen(maxNodes: Int = 140): String = readScreenRendered(maxNodes).text

    /**
     * v3.3: the screen from EVERY window (getWindows(): the app, dialogs,
     * system alerts, the keyboard), topmost first, plus a recent toast, with an
     * ALERT line when an error dialog/toast/snackbar is visible. v3.2 read only
     * rootInActiveWindow and never saw One UI's "Can't add recipient" dialog.
     */
    fun readScreenRendered(maxNodes: Int = 140): ai.jarvis.core.ScreenRenderer.Rendered {
        val wins = snapshotWindows()
        if (wins.none { it.root != null }) {
            return ai.jarvis.core.ScreenRenderer.Rendered(
                "SCREEN_UNAVAILABLE: no active window (the app may be protected or the screen is off)", null,
            )
        }
        val (w, h) = screenSize()
        val r = ai.jarvis.core.ScreenRenderer.render(wins, w, h, ownPackage = packageName, toast = recentToast(), maxNodes = maxNodes)
        if (r.alert == null) {
            val d = lastDialog?.takeIf { android.os.SystemClock.elapsedRealtime() - lastDialogAt < 3_000 }
            if (d != null && wins.none { win -> win.root?.let { root -> var hit = false; root.walk { n -> if (n.label != null && d.contains(n.label!!)) hit = true }; hit } == true && win.layer > 0 }) {
                return ai.jarvis.core.ScreenRenderer.Rendered("ALERT: \"$d\"\n" + r.text, d)
            }
        }
        return r
    }

    /** All windows as plain data. Falls back to the active window when getWindows() is empty. */
    fun snapshotWindows(): List<ai.jarvis.core.UiWindow> {
        val out = mutableListOf<ai.jarvis.core.UiWindow>()
        val list = runCatching { windows }.getOrNull().orEmpty()
        for (win in list) {
            val root = runCatching { win.root }.getOrNull()
            val b = Rect(); win.getBoundsInScreen(b)
            out += ai.jarvis.core.UiWindow(
                type = windowType(win.type),
                title = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) win.title?.toString() else null,
                pkg = root?.packageName?.toString(),
                active = win.isActive, focused = win.isFocused, layer = win.layer,
                l = b.left, t = b.top, r = b.right, b = b.bottom,
                root = root?.let { toUiNode(it, 0, intArrayOf(0)) },
            )
        }
        if (out.none { it.root != null }) {
            val root = rootInActiveWindow ?: return out
            val b = Rect(); root.getBoundsInScreen(b)
            out += ai.jarvis.core.UiWindow(pkg = root.packageName?.toString(), active = true, l = b.left, t = b.top, r = b.right, b = b.bottom,
                root = toUiNode(root, 0, intArrayOf(0)))
        }
        return out
    }

    private fun windowType(t: Int): String = when (t) {
        android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION -> "APPLICATION"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "INPUT_METHOD"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM -> "SYSTEM"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "ACCESSIBILITY_OVERLAY"
        else -> "OTHER"
    }

    fun toUiNode(n: AccessibilityNodeInfo, depth: Int, budget: IntArray): ai.jarvis.core.UiNode {
        budget[0]++
        val b = Rect(); n.getBoundsInScreen(b)
        val kids = if (depth > 40 || budget[0] > 600) emptyList() else
            (0 until n.childCount).mapNotNull { i -> n.getChild(i)?.let { toUiNode(it, depth + 1, budget) } }
        return ai.jarvis.core.UiNode(
            text = n.text?.toString(), desc = n.contentDescription?.toString(),
            hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.hintText?.toString() else null,
            resId = n.viewIdResourceName, className = n.className?.toString(),
            clickable = n.isClickable, editable = n.isEditable, scrollable = n.isScrollable,
            checkable = n.isCheckable, checked = n.isChecked, enabled = n.isEnabled, visible = n.isVisibleToUser,
            l = b.left, t = b.top, r = b.right, b = b.bottom, children = kids,
        )
    }

    /** Roots of all windows, topmost first (dialogs before the app under them). Keyboard excluded. */
    fun windowRoots(includeIme: Boolean = false): List<AccessibilityNodeInfo> {
        val list = runCatching { windows }.getOrNull().orEmpty()
            .filter { includeIme || it.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .sortedByDescending { it.layer }
            .mapNotNull { w -> runCatching { w.root }.getOrNull()?.takeIf { it.packageName?.toString() != packageName } }
        return list.ifEmpty { listOfNotNull(rootInActiveWindow) }
    }

    /** The keyboard window's root, when a keyboard is showing. */
    fun imeRoot(): AccessibilityNodeInfo? = runCatching { windows }.getOrNull().orEmpty()
        .firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { runCatching { it.root }.getOrNull() }

    /** Screen bounds of the visible keyboard window (useful for Samsung Keyboard Enter fallback). */
    fun imeBounds(): Rect? {
        val w = runCatching { windows }.getOrNull().orEmpty()
            .firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?: return null
        val r = Rect()
        w.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0) return r
        val root = runCatching { w.root }.getOrNull() ?: return null
        root.getBoundsInScreen(r)
        return r.takeIf { it.width() > 0 && it.height() > 0 }
    }

    /** Finds a visible editable node matching a requested target label/hint/resId. */
    fun findEditableByTarget(target: String): AccessibilityNodeInfo? {
        for (root in windowRoots()) {
            for ((node, ui) in flatten(root)) {
                if (!ui.editable) continue
                if (ai.jarvis.core.FieldKind.matchesTarget(target, ui.hint, ui.text, ui.resId, ui.desc)) {
                    return node
                }
            }
        }
        return null
    }

    fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var guard = 0
        while (current != null && guard++ < 6) {
            if (current.isClickable) return true
            current = current.parent
        }
        return false
    }

    /** Every node of [root] with its plain-data copy (no children), depth-first. */
    fun flatten(root: AccessibilityNodeInfo?, out: MutableList<Pair<AccessibilityNodeInfo, ai.jarvis.core.UiNode>> = mutableListOf(), depth: Int = 0): MutableList<Pair<AccessibilityNodeInfo, ai.jarvis.core.UiNode>> {
        if (root == null || depth > 40 || out.size > 600) return out
        if (root.isVisibleToUser) {
            val b = Rect(); root.getBoundsInScreen(b)
            out += root to ai.jarvis.core.UiNode(
                text = root.text?.toString(), desc = root.contentDescription?.toString(),
                hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) root.hintText?.toString() else null,
                resId = root.viewIdResourceName, className = root.className?.toString(),
                clickable = root.isClickable, editable = root.isEditable, enabled = root.isEnabled,
                l = b.left, t = b.top, r = b.right, b = b.bottom,
            )
        }
        for (i in 0 until root.childCount) flatten(root.getChild(i), out, depth + 1)
        return out
    }

    private fun labelOf(node: AccessibilityNodeInfo): String? {
        val text = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val desc = node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } else null
        return text ?: desc ?: hint
    }

    private fun roleOf(node: AccessibilityNodeInfo): String = when {
        node.isEditable -> "input"
        node.className?.contains("Button") == true -> "button"
        node.isClickable -> "clickable"
        node.isScrollable -> "scroll"
        node.className?.contains("Image") == true -> "image"
        else -> "text"
    }

    // ----------------------------------------------------------------- hands

    /**
     * v3.3: finds a node by its label in ALL windows, topmost first, so a
     * dialog's «OK» / «تأیید» is found even when the dialog is not the active
     * window. Exact matches beat prefix beats contains; Persian letter variants
     * (ي/ی، أ/ا) and OK/تأیید synonyms are folded (LabelMatch).
     */
    fun findByText(text: String, index: Int = 0): AccessibilityNodeInfo? {
        val roots = windowRoots()
        for (needle in ai.jarvis.core.LabelMatch.alternatives(text)) {
            val scored = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
            roots.forEachIndexed { wi, root ->
                val matches = mutableListOf<AccessibilityNodeInfo>()
                collectMatches(root, needle, matches, 0)
                matches.forEach { n ->
                    val sc = ai.jarvis.core.LabelMatch.score(labelOf(n), needle)
                    // topmost window first, then match quality
                    scored += (sc * 10 - wi) to n
                }
            }
            val ordered = scored.sortedByDescending { it.first }.map { it.second }
            ordered.getOrNull(index)?.let { return it }
        }
        return null
    }

    private fun collectMatches(
        node: AccessibilityNodeInfo?,
        needle: String,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int,
    ) {
        if (node == null || depth > 40 || out.size > 50) return
        val label = labelOf(node)
        if (label != null && node.isVisibleToUser && ai.jarvis.core.LabelMatch.score(label, needle) > 0) {
            out += node
        }
        for (i in 0 until node.childCount) collectMatches(node.getChild(i), needle, out, depth + 1)
    }

    fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var guard = 0
        while (current != null && guard++ < 6) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }

    fun longClickNode(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var guard = 0
        val longClickId = AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK.id
        while (current != null && guard++ < 6) {
            val hasLongAction = runCatching { current.actionList.any { it.id == longClickId } }.getOrDefault(false)
            if (current.isLongClickable || hasLongAction || current.isClickable) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
            }
            current = current.parent
        }
        return false
    }

    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = android.os.Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun focus(node: AccessibilityNodeInfo): Boolean =
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

    /** v3.2: the scrollable the next scroll acts on, with its on-screen bounds. */
    class ScrollTarget(val node: AccessibilityNodeInfo, val box: ScrollGeometry.Box)

    /**
     * v3.2: picks the LARGEST visible scrollable (vertical lists preferred for
     * up/down) instead of the first one depth-first, which on Samsung Settings
     * was often the collapsing app bar or a small container.
     */
    fun findScrollTarget(direction: String): ScrollTarget? {
        val root = rootInActiveWindow ?: return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val cands = mutableListOf<ScrollGeometry.Candidate>()
        collectScrollables(root, 0, nodes, cands)
        val (w, h) = screenSize()
        val i = ScrollGeometry.pick(cands, direction, w, h) ?: return null
        return ScrollTarget(nodes[i], cands[i].box)
    }

    private fun collectScrollables(
        node: AccessibilityNodeInfo?,
        depth: Int,
        nodes: MutableList<AccessibilityNodeInfo>,
        out: MutableList<ScrollGeometry.Candidate>,
    ) {
        if (node == null || depth > 40 || nodes.size > 40) return
        if (node.isScrollable && node.isVisibleToUser) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                nodes += node
                out += ScrollGeometry.Candidate(
                    ScrollGeometry.Box(r.left, r.top, r.right, r.bottom),
                    axisOf(node),
                )
            }
        }
        for (i in 0 until node.childCount) collectScrollables(node.getChild(i), depth + 1, nodes, out)
    }

    private fun axisOf(node: AccessibilityNodeInfo): Axis {
        val ids = runCatching { node.actionList.map { it.id } }.getOrDefault(emptyList())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val up = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            val down = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
            val left = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
            val right = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            val v = up in ids || down in ids
            val hz = left in ids || right in ids
            if (v && !hz) return Axis.VERTICAL
            if (hz && !v) return Axis.HORIZONTAL
        }
        val cls = node.className?.toString() ?: ""
        if (cls.contains("HorizontalScrollView") || cls.contains("ViewPager")) return Axis.HORIZONTAL
        node.collectionInfo?.let { ci ->
            if (ci.rowCount > 1 && ci.columnCount <= 1) return Axis.VERTICAL
            if (ci.columnCount > 1 && ci.rowCount <= 1) return Axis.HORIZONTAL
        }
        if (cls.contains("ListView") || cls.contains("RecyclerView") || cls.contains("ScrollView") ||
            cls.contains("GridView")
        ) return Axis.VERTICAL
        return Axis.UNKNOWN
    }

    /** Semantic scroll on one node. True only means the node accepted the action, NOT that anything moved. */
    fun scrollNode(node: AccessibilityNodeInfo, direction: String): Boolean {
        val primary = when (direction) {
            "up" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            "down" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else -> return false
        }
        if (node.performAction(primary)) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val alt = if (direction == "up") AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
            return node.performAction(alt)
        }
        return false
    }

    /** Kept for compatibility; v3.2 callers use findScrollTarget + scrollNode and verify the effect. */
    fun scroll(direction: String): Boolean {
        val target = findScrollTarget(direction)
        return target?.let { scrollNode(it.node, direction) } ?: false
    }

    /** Screen size from the active window's root bounds, falling back to display metrics. */
    fun screenSize(): Pair<Int, Int> {
        val r = Rect()
        rootInActiveWindow?.getBoundsInScreen(r)
        val m = resources.displayMetrics
        val w = if (r.width() > 0) maxOf(r.right, m.widthPixels) else m.widthPixels
        val h = if (r.height() > 0) maxOf(r.bottom, m.heightPixels) else m.heightPixels
        return w to h
    }

    /**
     * v3.2: a cheap fingerprint of what is on screen (labels + bounds of up to
     * 250 visible nodes). Two equal signatures before/after a scroll mean the
     * scroll had no visible effect.
     */
    fun screenSignature(): Long {
        val roots = runCatching { windows }.getOrNull().orEmpty()
            .filter {
                it.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                    it.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            }
            .sortedByDescending { it.layer }
            .mapNotNull { w ->
                val r = runCatching { w.root }.getOrNull() ?: return@mapNotNull null
                val pkg = r.packageName?.toString()
                if (pkg == packageName) return@mapNotNull null
                val wb = Rect()
                w.getBoundsInScreen(wb)
                if (pkg == "com.android.systemui" && wb.top == 0 && wb.bottom in 1..150) return@mapNotNull null
                r
            }
            .ifEmpty { listOfNotNull(rootInActiveWindow) }
        if (roots.isEmpty()) return 0L
        var hash = 1125899906842597L
        val count = intArrayOf(0)
        fun mix(v: Int) { hash = 31 * hash + v }
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || count[0] > 250) return
            if (node.isVisibleToUser) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    count[0]++
                    mix(r.left / 16); mix(r.top / 16); mix(r.right / 16); mix(r.bottom / 16)
                    mix((node.text?.toString() ?: node.contentDescription?.toString() ?: "").hashCode())
                }
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        for (root in roots) {
            mix((root.packageName?.toString() ?: "").hashCode())
            visit(root, 0)
        }
        return hash
    }

    /**
     * Screenshot through the accessibility service (Android 11+): no
     * MediaProjection prompt, no extra foreground service. Blocks up to 2.5 s.
     * Returns null on secure (FLAG_SECURE) screens such as bank gateways.
     */
    fun captureBlocking(): android.graphics.Bitmap? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        val latch = java.util.concurrent.CountDownLatch(1)
        var out: android.graphics.Bitmap? = null
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                shotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val hw = android.graphics.Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        out = hw?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                        result.hardwareBuffer.close()
                        latch.countDown()
                    }
                    override fun onFailure(errorCode: Int) { latch.countDown() }
                },
            )
            latch.await(2500, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            return null
        }
        return out
    }

    private val shotExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun globalBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun globalHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun globalRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun globalNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun globalQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    companion object {
        @Volatile
        var instance: AccessibilityBridge? = null
            private set

        val connected = MutableStateFlow(false)
        val lastForeground = MutableStateFlow<String?>(null)

        fun isConnected(): Boolean = instance != null

        fun foregroundPackage(): String? = instance?.rootInActiveWindow?.packageName?.toString()
            ?: lastForeground.value
    }
}
