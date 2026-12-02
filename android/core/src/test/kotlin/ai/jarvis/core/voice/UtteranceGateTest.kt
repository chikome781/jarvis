package ai.jarvis.core.voice

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UtteranceGateTest {
    @Test fun `fragments blocked while real commands pass`() {
        for (bad in listOf("", "وای", "بچه‌ها یه", "آره", "خب")) {
            assertFalse(UtteranceGate.isActionable(bad), "expected non-actionable: $bad")
        }
        assertTrue(UtteranceGate.isActionable("آره", awaitingReply = true))
        for (good in listOf("باز کن", "برو اکسپلور", "Setting رو باز کن", "این چیه")) {
            assertTrue(UtteranceGate.isActionable(good), "expected actionable: $good")
        }
    }
}
