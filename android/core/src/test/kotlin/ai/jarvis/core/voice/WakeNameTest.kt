package ai.jarvis.core.voice

import ai.jarvis.core.ConverseResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WakeNameTest {
    @Test fun `bare wake names are detected and never start a task`() {
        for (w in listOf("جارویس", "هی جارویس", "Jarvis", "Hey Jarvis")) {
            assertTrue(VoiceIntents.isWakeName(w), w)
            val dec = TurnSpeech.decide(ConverseResponse("تست", "task", w), userText = w)
            assertEquals("بله؟", dec.text)
        }
        assertFalse(VoiceIntents.isWakeName("جارویس تنظیمات را باز کن"))
    }
}
