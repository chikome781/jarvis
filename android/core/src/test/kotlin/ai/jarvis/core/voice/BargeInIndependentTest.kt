package ai.jarvis.core.voice

import kotlin.test.Test
import kotlin.test.assertEquals

class BargeInIndependentTest {
    @Test fun `bargeIn works even when stopListen is false`() {
        assertEquals(
            TurnSpeech.BargeInAction.STOP_VOICE,
            TurnSpeech.BargeInPolicy.onSpeechOnset(bargeInEnabled = true, stopListen = false),
        )
        assertEquals(
            TurnSpeech.BargeInAction.NONE,
            TurnSpeech.BargeInPolicy.onSpeechOnset(bargeInEnabled = false, stopListen = true),
        )
    }
}
