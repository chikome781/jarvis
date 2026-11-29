package ai.jarvis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** v3.3: the observation must show dialogs/toasts from ALL windows (getWindows()). */
class ScreenRendererTest {

    private val messagesApp = UiWindow(
        type = "APPLICATION", pkg = "com.samsung.android.messaging", layer = 1, active = false,
        l = 0, t = 0, r = 1080, b = 2340,
        root = UiNode(className = "android.widget.FrameLayout", l = 0, t = 0, r = 1080, b = 2340, children = listOf(
            UiNode(text = "New conversation", l = 40, t = 80, r = 600, b = 160),
            UiNode(editable = true, text = "۰۹۳۷۳۱۱۷۸۸۸", hint = "Enter recipient", resId = "com.samsung.android.messaging:id/recipients_editor_to", clickable = true, l = 120, t = 200, r = 900, b = 280),
            UiNode(desc = "Send", clickable = true, resId = "com.samsung.android.messaging:id/send_button", l = 950, t = 2200, r = 1060, b = 2300),
        )),
    )

    /** One UI's "Can't add recipient" AlertDialog — a separate, smaller window on top. */
    private val dialog = UiWindow(
        type = "APPLICATION", pkg = "com.samsung.android.messaging", layer = 2, active = true, focused = true,
        l = 40, t = 1500, r = 1040, b = 2250,
        root = UiNode(className = "android.widget.FrameLayout", resId = "android:id/parentPanel", l = 40, t = 1500, r = 1040, b = 2250, children = listOf(
            UiNode(text = "Can't add recipient", resId = "android:id/alertTitle", l = 80, t = 1540, r = 1000, b = 1620),
            UiNode(text = "Their phone number isn't valid.", resId = "android:id/message", l = 80, t = 1640, r = 1000, b = 1760),
            UiNode(text = "OK", className = "android.widget.Button", clickable = true, resId = "android:id/button1", l = 800, t = 2120, r = 1000, b = 2220),
        )),
    )

    private val keyboard = UiWindow(type = "INPUT_METHOD", pkg = "com.samsung.android.honeyboard", layer = 3,
        l = 0, t = 1500, r = 1080, b = 2340, root = UiNode(desc = "Enter", clickable = true, l = 900, t = 2200, r = 1060, b = 2330))

    @Test fun `samsung cant-add-recipient dialog is in the observation with a tappable OK`() {
        val r = ScreenRenderer.render(listOf(messagesApp, dialog, keyboard), 1080, 2340, ownPackage = "ai.jarvis.app")
        assertEquals("Can't add recipient / Their phone number isn't valid.", r.alert)
        assertTrue(r.text.startsWith("ALERT: \"Can't add recipient"), r.text)
        assertTrue(r.text.contains("DIALOG"), r.text)
        assertTrue(Regex("""button "OK" id=button1 .*C""").containsMatchIn(r.text), r.text)
        // the dialog (top layer) is listed before the app underneath
        assertTrue(r.text.indexOf("Their phone number") < r.text.indexOf("New conversation"))
        assertTrue(r.text.contains("KEYBOARD: open"))
    }

    @Test fun `a clean screen has no alert`() {
        val r = ScreenRenderer.render(listOf(messagesApp), 1080, 2340)
        assertNull(r.alert)
        assertTrue(r.text.startsWith("APP: com.samsung.android.messaging"))
    }

    @Test fun `a toast becomes an alert`() {
        val r = ScreenRenderer.render(listOf(messagesApp), 1080, 2340, toast = "Message not sent")
        assertEquals("Message not sent", r.alert)
        assertTrue(r.text.contains("TOAST: \"Message not sent\""))
    }

    @Test fun `a snackbar error inside the app is an alert`() {
        val app = messagesApp.copy(root = messagesApp.root!!.copy(children = messagesApp.root!!.children +
            UiNode(text = "Couldn't send. Tap to try again.", resId = "com.x:id/snackbar_text", l = 0, t = 2000, r = 1080, b = 2100)))
        assertNotNull(ScreenRenderer.render(listOf(app), 1080, 2340).alert)
    }

    @Test fun `jarvis own overlay is not part of the screen`() {
        val own = UiWindow(pkg = "ai.jarvis.app", layer = 9, l = 0, t = 0, r = 1080, b = 300,
            root = UiNode(text = "در حال انجام…", l = 0, t = 0, r = 1080, b = 300))
        val r = ScreenRenderer.render(listOf(messagesApp, own), 1080, 2340, ownPackage = "ai.jarvis.app")
        assertTrue(!r.text.contains("در حال انجام"))
        assertNull(r.alert)
    }
}
