package ai.jarvis.core.voice

import ai.jarvis.core.ConverseResponse
import ai.jarvis.core.RunResult
import ai.jarvis.core.StopReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TurnSpeechTest {
    @Test fun `pre-task reply is suppressed`() {
        val resp = ConverseResponse("باشه عرفان، الان تنظیمات رو باز می‌کنم.", "task", "تنظیمات رو باز کن")
        val dec = TurnSpeech.decide(resp)
        assertFalse(dec.speak)
    }

    @Test fun `done generic reply is silent and cancel is silent`() {
        val resp = ConverseResponse("باشه", "task", "باز کن")
        assertFalse(TurnSpeech.decide(resp, RunResult(StopReason.DONE, "انجام شد، برنامه تنظیمات باز شد.", emptyList(), 1)).speak)
        assertFalse(TurnSpeech.decide(resp, RunResult(StopReason.CANCELLED, "", emptyList(), 1)).speak)
        assertFalse(TurnSpeech.decide(resp, null).speak)
    }

    @Test fun `wake name during active task is silent`() {
        val dec = TurnSpeech.decide(null, userText = "جارویس", taskActive = true)
        assertFalse(dec.speak)
        val idle = TurnSpeech.decide(null, userText = "جارویس", taskActive = false)
        assertTrue(idle.speak)
        assertEquals("بله؟", idle.text)
    }
}
