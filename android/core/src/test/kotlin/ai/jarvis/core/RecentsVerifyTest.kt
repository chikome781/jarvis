package ai.jarvis.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecentsVerifyTest {
    @Test fun `unknown card prevents false empty claim`() {
        val cards = listOf(UiNode(text = "UnknownWeirdAppXYZ", clickable = true, l = 50, t = 200, r = 900, b = 1500))
        assertFalse(ScreenActions.verifiedEmpty(cards, setOf("Instagram")))
        assertTrue(ScreenActions.verifiedEmpty(listOf(UiNode(text = "No recently used apps")), emptySet()))
        assertTrue(ScreenActions.verifiedEmpty(listOf(UiNode(text = "Close all", clickable = true)), emptySet()))
    }
}
