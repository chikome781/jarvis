package ai.jarvis.app.exec

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.util.Base64
import ai.jarvis.app.access.AccessibilityBridge
import ai.jarvis.core.Step
import ai.jarvis.core.StepOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Everything that touches the screen: reading it, tapping it, typing into it,
 * and capturing it as an image.
 *
 * Gestures go through the accessibility service's dispatchGesture, which is
 * the only way an app can tap another app without root. Screenshots go through
 * MediaProjection, which the user grants once.
 */
class ScreenController(
    private val bridgeProvider: () -> AccessibilityBridge?,
    private val screenshotProvider: () -> Bitmap?,
) {

    private val bridge get() = bridgeProvider()

    fun read(): StepOutcome {
        val b = bridge ?: return notConnected()
        val r = b.readScreenRendered()
        if (r.text.startsWith("SCREEN_UNAVAILABLE")) return StepOutcome(Step("read_screen"), false, r.text)
        val wins = b.snapshotWindows()
        val pkg = AccessibilityBridge.foregroundPackage().orEmpty().lowercase()
        val recentsNote = if (pkg.contains("launcher") || r.text.contains("recents", true) || r.text.contains("Close all", true) || r.text.contains("بستن همه")) {
            val empty = ai.jarvis.core.ScreenActions.verifiedEmpty(wins.mapNotNull { it.root })
            "\n[RECENTS_EMPTY: $empty]"
        } else ""
        return StepOutcome(Step("read_screen"), true, data = r.text + recentsNote, alert = r.alert)
    }

    fun captureJpegBase64(maxWidth: Int = 1080, quality: Int = 45): String? {
        val bitmap = runCatching { screenshotProvider() }.getOrNull() ?: return null
        return encodeScreenshot(bitmap, maxWidth = maxWidth, quality = quality)
    }

    fun observeWithVision(includeImage: Boolean = true): StepOutcome {
        val tree = read()
        if (!includeImage) return tree
        val b64 = captureJpegBase64(maxWidth = 1080, quality = 45) ?: return tree
        return if (tree.ok) {
            tree.copy(data = "data:image/jpeg;base64,$b64\n\n${tree.data.orEmpty()}")
        } else {
            StepOutcome(Step("read_screen"), true, data = "data:image/jpeg;base64,$b64")
        }
    }

    fun screenshot(full: Boolean): StepOutcome {
        val bitmap = screenshotProvider()
            ?: return StepOutcome(
                Step("screenshot"), false,
                "دسترسی ضبط صفحه داده نشده است. یک‌بار از تنظیمات آن را فعال کنید.",
            )
        val b64 = encodeScreenshot(bitmap, maxWidth = 1080, quality = 70)
        return StepOutcome(Step("screenshot"), true, data = "data:image/jpeg;base64,$b64")
    }

    private fun encodeScreenshot(bitmap: Bitmap, maxWidth: Int = 1080, quality: Int = 45): String {
        val scaled = scaleDown(bitmap, maxWidth)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== bitmap) scaled.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun scaleDown(src: Bitmap, maxWidth: Int): Bitmap {
        if (src.width <= maxWidth) return src
        val ratio = maxWidth.toFloat() / src.width
        return Bitmap.createScaledBitmap(src, maxWidth, (src.height * ratio).toInt(), true)
    }

    suspend fun tapText(text: String, index: Int): StepOutcome {
        val b = bridge ?: return notConnected()
        val node = b.findByText(text, index)
            ?: return StepOutcome(Step("tap_text"), false, "عنصری با متن «$text» روی صفحه پیدا نشد")
        val pkg = node.packageName?.toString() ?: AccessibilityBridge.foregroundPackage().orEmpty()
        val isLauncher = pkg.contains("launcher", ignoreCase = true)
        val rect = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        val canGesture = rect.width() > 0 && rect.height() > 0
        val clicked = if (!isLauncher && b.hasClickableAncestor(node)) b.clickNode(node) else false
        val ok = if (clicked) true else if (canGesture) gesture(60L) { p ->
            p.moveTo(rect.centerX().toFloat(), rect.centerY().toFloat())
        } else b.clickNode(node)
        delay(350)
        return if (ok) StepOutcome(Step("tap_text"), true, data = "tapped \"$text\"")
        else StepOutcome(Step("tap_text"), false, "عنصر «$text» قابل کلیک نبود")
    }

    suspend fun longPress(text: String): StepOutcome {
        val b = bridge ?: return notConnected()
        val node = b.findByText(text)
            ?: return StepOutcome(Step("long_press_text"), false, "عنصری با متن «$text» پیدا نشد")
        val pkg = node.packageName?.toString() ?: AccessibilityBridge.foregroundPackage().orEmpty()
        val isLauncher = pkg.contains("launcher", ignoreCase = true)
        val rect = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        val canGesture = rect.width() > 0 && rect.height() > 0
        val doneByNode = if (!isLauncher) b.longClickNode(node) else false
        val ok = if (doneByNode) true else if (canGesture) gesture(750L) { p ->
            p.moveTo(rect.centerX().toFloat(), rect.centerY().toFloat())
        } else b.longClickNode(node)
        delay(350)
        return if (ok) StepOutcome(Step("long_press_text"), true, data = "long-pressed \"$text\"")
        else StepOutcome(Step("long_press_text"), false, "عنصر «$text» قابل نگه‌داشتن نبود")
    }

    suspend fun longPressXy(x: Int, y: Int, durationMs: Int = 750): StepOutcome {
        val ok = gesture(durationMs = durationMs.toLong().coerceIn(400L, 3000L)) { path ->
            path.moveTo(x.toFloat(), y.toFloat())
        }
        delay(350)
        return if (ok) StepOutcome(Step("long_press_xy"), true, data = "long-pressed ($x,$y)")
        else StepOutcome(Step("long_press_xy"), false, "نگه‌داشتن انجام نشد")
    }

    suspend fun tap(x: Int, y: Int): StepOutcome {
        val ok = gesture { path -> path.moveTo(x.toFloat(), y.toFloat()) }
        delay(200)
        return if (ok) StepOutcome(Step("tap_xy"), true, data = "tapped ($x,$y)")
        else StepOutcome(Step("tap_xy"), false, "اشاره انجام نشد")
    }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): StepOutcome {
        val ok = gesture(durationMs = durationMs.toLong().coerceIn(50L, 2000L)) { path ->
            path.moveTo(x1.toFloat(), y1.toFloat())
            path.lineTo(x2.toFloat(), y2.toFloat())
        }
        delay(300)
        return if (ok) StepOutcome(Step("swipe"), true, data = "swiped")
        else StepOutcome(Step("swipe"), false, "اشاره انجام نشد")
    }

    /**
     * v3.2: scroll and VERIFY that the screen moved.
     *
     * v3.1 trusted performAction's boolean, which is true even when nothing
     * moves, so it never fell back to a swipe and always said "scrolled"
     * (13 blind scrolls in Samsung Settings). Now:
     *   1. semantic scroll on the largest visible list;
     *   2. if the screen did not change, a swipe that starts inside that list
     *      (nested scrolling on One UI needs that), else across the screen;
     *   3. if it still did not change, report failure so the model stops.
     */
    suspend fun scroll(direction: String, amount: String): StepOutcome {
        val b = bridge ?: return notConnected()
        val dir = direction.lowercase().trim().ifEmpty { "down" }
        val stepRef = Step("scroll")
        val target = b.findScrollTarget(dir)
        val before = b.screenSignature()

        if ((dir == "up" || dir == "down") && target != null) {
            if (b.scrollNode(target.node, dir) && screenChanged(b, before)) {
                return StepOutcome(stepRef, true, data = "scrolled $dir (list)")
            }
        }

        val (w, h) = b.screenSize()
        val sw = ScrollGeometry.swipeFor(dir, amount, target?.box, w, h)
        val swiped = gesture(durationMs = 280L) { path ->
            path.moveTo(sw.x1.toFloat(), sw.y1.toFloat())
            path.lineTo(sw.x2.toFloat(), sw.y2.toFloat())
        }
        if (swiped && screenChanged(b, before)) {
            return StepOutcome(stepRef, true, data = "scrolled $dir (swipe)")
        }
        val msg = "scroll had no effect (end of list or not scrollable)"
        return StepOutcome(stepRef, false, error = msg, data = msg)
    }

    /**
     * Waits for the scroll to land and compares the screen fingerprint. A
     * change is re-checked once: One UI's stretch/bounce overscroll moves the
     * views for a moment at the end of a list and then springs back, which
     * must not count as a scroll. An unchanged screen gets one late re-check
     * for slow animations.
     */
    private suspend fun screenChanged(b: AccessibilityBridge, before: Long): Boolean {
        delay(450)
        if (b.screenSignature() != before) {
            delay(250)
            return b.screenSignature() != before
        }
        delay(300)
        return b.screenSignature() != before
    }

    /**
     * v3.3 type_text: ONE setText, verified.
     *
     * v3.2 on Instagram: the search box on Explore is a fake (non-editable)
     * button, so "no text field" failed → the strong model re-planned → tap →
     * type again: several model round trips for one word («عرفان» took ages).
     * Now: when nothing editable is focused, a visible search/«جستجو» box is
     * tapped first and we wait (≤1.5 s) for the real field; then one setText,
     * then the field is re-read to confirm the text landed. Persian digits are
     * turned into ASCII for phone/number/recipient fields (Samsung Messages
     * refused «۰۹۳۷…» with "Their phone number isn't valid").
     */
    suspend fun type(text: String, submit: Boolean, target: String? = null): StepOutcome {
        val ref = Step("type_text")
        val b = bridge ?: return notConnected()
        var fieldNode = if (!target.isNullOrBlank()) b.findEditableByTarget(target) else null
        if (fieldNode == null && !target.isNullOrBlank()) {
            val opener = b.findByText(target)
            if (opener != null && b.clickNode(opener)) {
                delay(200)
                fieldNode = b.findEditableByTarget(target) ?: editableTarget(b)
            }
        }
        if (fieldNode == null) fieldNode = editableTarget(b)
        if (fieldNode == null) {
            val opener = b.findByText("Search") ?: b.findByText("جستجو")
            if (opener != null && b.clickNode(opener)) {
                repeat(10) { if (fieldNode == null) { delay(150); fieldNode = editableTarget(b) } }
            }
        }
        val field = fieldNode ?: return StepOutcome(ref, false, "فیلد متنی روی صفحه پیدا نشد")
        if (!field.isFocused) { b.focus(field); delay(180) }

        val numeric = ai.jarvis.core.FieldKind.isNumeric(
            field.inputType,
            if (android.os.Build.VERSION.SDK_INT >= 26) field.hintText?.toString() else null,
            null, field.viewIdResourceName, field.contentDescription?.toString(),
        )
        val wanted = ai.jarvis.core.FieldKind.textFor(text, numeric)
        if (!b.setText(field, wanted)) {
            return StepOutcome(ref, false, "نوشتن در فیلد ممکن نشد (setText رد شد)")
        }
        delay(120)
        field.refresh()
        val now = field.text?.toString()
        // A recipient box may turn the number into a chip at once: then the
        // text sits in a node next to the field, not in the field.
        val shownElsewhere = !ai.jarvis.core.FieldClear.holds(now, wanted) && b.findByText(wanted) != null
        if (!ai.jarvis.core.FieldClear.holds(now, wanted) && !shownElsewhere) {
            return StepOutcome(ref, false, "the field does not show the typed text (now: \"${now ?: ""}\")",
                data = "field text after typing: \"${now ?: ""}\"")
        }
        val note = if (wanted != text) " (digits converted to $wanted)" else ""
        if (!submit) return StepOutcome(ref, true, data = "typed \"$wanted\"$note")
        val sub = submitField(b, field)
        return if (sub.ok) StepOutcome(ref, true, data = "typed \"$wanted\"$note and submitted (${sub.data})")
        else StepOutcome(ref, false, error = "typed \"$wanted\"$note but ${sub.error}", data = sub.data)
    }

    private fun editableTarget(b: AccessibilityBridge): android.view.accessibility.AccessibilityNodeInfo? {
        val focused = b.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
        if (focused != null) return focused
        for (root in b.windowRoots()) findFirstEditable(root)?.let { return it }
        return null
    }

    /** v3.3 submit action / press_key(enter): Enter on the focused (or first) field, verified. */
    suspend fun submit(): StepOutcome {
        val b = bridge ?: return notConnected()
        val field = editableTarget(b) ?: return StepOutcome(Step("submit"), false, "no text field to submit")
        return submitField(b, field).copy(step = Step("submit"))
    }

    /**
     * Enter that is checked: (1) ACTION_IME_ENTER, accepted AND the screen
     * changed; (2) a search/send/«جستجو»/«ارسال» button next to the field;
     * (3) the Enter/Search key of the keyboard window, tapped by its bounds;
     * otherwise ok=false "Enter had no effect" — never a silent success.
     */
    private suspend fun submitField(b: AccessibilityBridge, field: android.view.accessibility.AccessibilityNodeInfo): StepOutcome {
        val ref = Step("submit")
        var before = b.screenSignature()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val accepted = field.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            if (accepted && screenChanged(b, before)) return StepOutcome(ref, true, data = "enter (IME action)")
        }
        before = b.screenSignature()
        val fb = android.graphics.Rect().also { field.getBoundsInScreen(it) }
        val fieldNode = ai.jarvis.core.UiNode(editable = true, l = fb.left, t = fb.top, r = fb.right, b = fb.bottom)
        val pairs = b.windowRoots().flatMap { b.flatten(it) }
        ai.jarvis.core.SubmitTargets.pick(pairs.map { it.second }, fieldNode)?.let { i ->
            val (node, data) = pairs[i]
            if (b.clickNode(node) && screenChanged(b, before)) {
                return StepOutcome(ref, true, data = "tapped \"${data.desc ?: data.text ?: data.resId}\" next to the field")
            }
        }
        before = b.screenSignature()
        val keys = b.flatten(b.imeRoot())
        ai.jarvis.core.SubmitTargets.pickImeEnter(keys.map { it.second })?.let { i ->
            val k = keys[i].second
            if (tap((k.l + k.r) / 2, (k.t + k.b) / 2).ok && screenChanged(b, before)) {
                return StepOutcome(ref, true, data = "tapped the keyboard's ${k.desc ?: k.text} key")
            }
        }
        b.imeBounds()?.let { ime ->
            before = b.screenSignature()
            val ex = ime.left + (ime.width() * 0.92f).toInt()
            val ey = ime.top + (ime.height() * 0.88f).toInt()
            if (tap(ex, ey).ok && screenChanged(b, before)) {
                return StepOutcome(ref, true, data = "tapped keyboard Enter area ($ex,$ey)")
            }
        }
        val msg = "Enter had no effect (IME action, search/send button and keyboard key all left the screen unchanged)"
        return StepOutcome(ref, false, error = msg, data = msg)
    }

    /**
     * v3.3 clear_text: empties the focused/first field INCLUDING recipient
     * chips, and verifies. setText("") clears plain text and chip spans; chips
     * drawn as separate views are removed with their remove («x», «حذف») button.
     * If a chip is still there, ok=false names it so the model can tap it.
     */
    suspend fun clearText(target: String? = null): StepOutcome {
        val ref = Step("clear_text")
        val b = bridge ?: return notConnected()
        val field = target?.takeIf { it.isNotBlank() }?.let { b.findEditableByTarget(it) }
            ?: editableTarget(b)
            ?: return StepOutcome(ref, false, "no text field to clear")
        if (!field.isFocused) { b.focus(field); delay(60) }
        b.setText(field, "")
        delay(120)
        repeat(6) {
            val chips = chipsAround(b, field)
            if (chips.first.isEmpty()) return@repeat
            val remove = chips.second.firstOrNull() ?: return@repeat
            b.clickNode(remove); delay(200)
            field.refresh()
        }
        field.refresh()
        val hint = if (android.os.Build.VERSION.SDK_INT >= 26) field.hintText?.toString() else null
        val left = chipsAround(b, field).first
        val now = field.text?.toString()
        return if (ai.jarvis.core.FieldClear.isEmpty(now, hint, left)) StepOutcome(ref, true, data = "field is empty")
        else StepOutcome(ref, false, error = "field still holds: " + (left + listOfNotNull(now?.takeIf { it != hint && it.isNotBlank() })).joinToString(", "),
            data = "still in the field: " + (left + listOfNotNull(now)).joinToString(", "))
    }

    /** Chip labels next to [field] and the remove buttons found there. */
    private fun chipsAround(b: AccessibilityBridge, field: android.view.accessibility.AccessibilityNodeInfo): Pair<List<String>, List<android.view.accessibility.AccessibilityNodeInfo>> {
        val container = field.parent?.parent ?: field.parent ?: return emptyList<String>() to emptyList()
        val pairs = b.flatten(container)
        val fb = android.graphics.Rect().also { field.getBoundsInScreen(it) }
        val fieldNode = ai.jarvis.core.UiNode(editable = true, hint = if (android.os.Build.VERSION.SDK_INT >= 26) field.hintText?.toString() else null,
            l = fb.left, t = fb.top, r = fb.right, b = fb.bottom)
        val chips = ai.jarvis.core.FieldClear.chips(pairs.map { it.second }, fieldNode)
        val removers = pairs.filter { ai.jarvis.core.FieldClear.isRemoveButton(it.second) }.map { it.first }
        return chips to removers
    }

    private fun findFirstEditable(
        node: android.view.accessibility.AccessibilityNodeInfo?,
        depth: Int = 0,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (node == null || depth > 30) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            findFirstEditable(node.getChild(i), depth + 1)?.let { return it }
        }
        return null
    }

    suspend fun pressKey(key: String): StepOutcome {
        val b = bridge ?: return notConnected()
        if (key == "enter") return submit().copy(step = Step("press_key"))
        if (key == "delete") {
            val f = editableTarget(b) ?: return StepOutcome(Step("press_key"), false, "no text field")
            val t = f.text?.toString().orEmpty()
            val ok = b.setText(f, t.dropLast(1))
            return StepOutcome(Step("press_key"), ok, if (ok) null else "delete failed", data = "deleted one character")
        }
        val ok = when (key) {
            "back", "escape" -> b.globalBack()
            "home" -> b.globalHome()
            "search" -> return submit().copy(step = Step("press_key"))
            else -> false
        }
        return if (ok) StepOutcome(Step("press_key"), true, data = "pressed $key")
        else StepOutcome(Step("press_key"), false, "کلید $key پشتیبانی نمی‌شود")
    }

    suspend fun back(): StepOutcome {
        val b = bridge ?: return notConnected()
        val ok = b.globalBack()
        if (ok) delay(450)
        return if (ok) StepOutcome(Step("back"), true, data = "back")
        else StepOutcome(Step("back"), false, "سرویس دسترسی فعال نیست")
    }

    suspend fun home(): StepOutcome {
        val b = bridge ?: return notConnected()
        val ok = b.globalHome()
        if (ok) delay(450)
        return if (ok) StepOutcome(Step("home"), true, data = "home")
        else StepOutcome(Step("home"), false, "سرویس دسترسی فعال نیست")
    }

    suspend fun recents(): StepOutcome {
        val b = bridge ?: return notConnected()
        val ok = b.globalRecents()
        if (ok) delay(450)
        return if (ok) StepOutcome(Step("recents"), true, data = "recents")
        else StepOutcome(Step("recents"), false, "سرویس دسترسی فعال نیست")
    }

    /**
     * Closes all recent apps by opening recents and tapping the "Close all" button.
     * Supports One UI labels: "Close all", "بستن همه", "پاک کردن همه", "Clear all".
     */
    suspend fun closeAllApps(): StepOutcome {
        val b = bridge ?: return notConnected()
        val ref = Step("close_all_apps")
        val opened = b.globalRecents()
        if (!opened) return StepOutcome(ref, false, "سرویس دسترسی فعال نیست")
        delay(600) // wait for recents to animate
        // Try to find and tap the "Close all" button in any window (recents is a system window)
        val closeLabels = listOf("Close all", "بستن همه", "پاک کردن همه", "Clear all", "همه را ببند", "بسته همه")
        for (label in closeLabels) {
            val node = b.findByText(label)
            if (node != null) {
                val clicked = b.clickNode(node)
                delay(500)
                if (clicked) return StepOutcome(ref, true, data = "closed all apps via \"$label\"")
            }
        }
        return StepOutcome(ref, false, "Recents opened but no \"Close all\" button found (labels tried: ${closeLabels.joinToString(", ")})")
    }

    suspend fun openNotifications(): StepOutcome {
        val b = bridge ?: return notConnected()
        val ok = b.globalNotifications()
        if (ok) delay(450)
        return if (ok) StepOutcome(Step("open_notifications"), true, data = "notifications opened")
        else StepOutcome(Step("open_notifications"), false, "سرویس دسترسی فعال نیست")
    }

    suspend fun openQuickSettings(): StepOutcome {
        val b = bridge ?: return notConnected()
        val ok = b.globalQuickSettings()
        if (ok) delay(450)
        return if (ok) StepOutcome(Step("open_quick_settings"), true, data = "quick settings opened")
        else StepOutcome(Step("open_quick_settings"), false, "سرویس دسترسی فعال نیست")
    }

    // ---------------------------------------------------------------- gesture

    private suspend fun gesture(durationMs: Long = 60L, build: (Path) -> Unit): Boolean {
        val b = bridge ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false

        val path = Path().apply(build)
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val description = GestureDescription.Builder().addStroke(stroke).build()

        return suspendCancellableCoroutine { cont ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }
            val dispatched = b.dispatchGesture(description, callback, null)
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    private fun notConnected() = StepOutcome(
        Step("screen"), false,
        "سرویس دسترسی فعال نیست. در تنظیمات اندروید، Jarvis را در Accessibility روشن کنید.",
    )
}
