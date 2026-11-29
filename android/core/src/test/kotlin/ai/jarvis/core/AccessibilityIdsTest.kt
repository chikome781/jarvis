package ai.jarvis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AccessibilityIdsTest {
    private val pkg = "ai.jarvis.app.debug"
    private val cls = "ai.jarvis.app.access.AccessibilityBridge"

    @Test fun `full and short forms both match, others do not`() {
        assertTrue(AccessibilityIds.isEnabled("$pkg/$cls", pkg, cls))
        assertTrue(AccessibilityIds.isEnabled("com.samsung.accessibility/.universalswitch.UniversalSwitchService:$pkg/$cls", pkg, cls))
        // Short form only works when the class is inside the package name.
        assertTrue(AccessibilityIds.isEnabled("ai.jarvis.app/.access.AccessibilityBridge", "ai.jarvis.app", cls))
        // The release package must not match the debug one, and vice versa.
        assertFalse(AccessibilityIds.isEnabled("ai.jarvis.app/$cls", pkg, cls))
        assertFalse(AccessibilityIds.isEnabled("", pkg, cls))
        assertFalse(AccessibilityIds.isEnabled(null, pkg, cls))
        assertFalse(AccessibilityIds.isEnabled("garbage::/x", pkg, cls))
        assertEquals("a.b" to "a.b.C", AccessibilityIds.parse("a.b/.C"))
    }
}
