package ai.jarvis.core.voice

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** v3.3 bug E: "I speak and it hasn't heard yet; when I start over it only then hears". */
class ListeningV33Test {
    private val rnd = Random(11)
    private fun noise(ms: Int, amp: Int = 60) = ShortArray(16 * ms) { (rnd.nextInt(-amp, amp + 1)).toShort() }
    private fun voice(ms: Int, amp: Double = 4000.0) = ShortArray(16 * ms) { i ->
        (amp * (0.6 + 0.4 * sin(2 * PI * 4 * i / 16000.0)) * sin(2 * PI * 180 * i / 16000.0) + rnd.nextInt(-60, 61)).toInt().toShort()
    }

    private fun events(e: Endpointer, vararg parts: ShortArray): List<Endpointer.Event> {
        val all = parts.fold(ShortArray(0)) { a, b -> a + b }
        val out = mutableListOf<Endpointer.Event>()
        var i = 0
        while (i + e.frameSamples <= all.size) {
            val ev = e.offer(all.copyOfRange(i, i + e.frameSamples))
            if (ev != Endpointer.Event.NONE) out += ev
            i += e.frameSamples
        }
        return out
    }

    @Test fun `speech right after a loud TTS tail is still heard (no restart needed)`() {
        // The recorder starts while the loudspeaker still plays the end of
        // «بله عرفان!»; the user answers immediately at a normal level.
        val e = Endpointer(startTimeoutMs = 7000, endSilenceMs = 900)
        val ev = events(e, voice(200, amp = 3500.0), voice(1500, amp = 3000.0), noise(1200))
        assertTrue(Endpointer.Event.SPEECH_START in ev, "speech never detected: $ev")
        assertEquals(Endpointer.Event.END, ev.last())
    }

    @Test fun `recorder warm-up zeros do not hide quiet speech`() {
        val e = Endpointer(endSilenceMs = 800)
        val ev = events(e, ShortArray(16 * 80), noise(150), voice(1200, amp = 900.0), noise(1000))
        assertEquals(listOf(Endpointer.Event.SPEECH_START, Endpointer.Event.END), ev)
    }

    @Test fun `mic opens only after TTS ended and the tail settled`() {
        val g = ListenGate(settleMs = 200)
        g.onSpeakStart()
        assertFalse(g.micAllowed(1_000))
        assertFalse(g.onMicOpen(1_000), "mic must not open while Jarvis speaks")
        g.onSpeakEnd(2_000)
        assertFalse(g.micAllowed(2_100))
        assertEquals(100, g.waitMs(2_100))
        assertTrue(g.micAllowed(2_200))
        assertTrue(g.onMicOpen(2_200))
        assertEquals(ListenGate.State.LISTENING, g.state)
        g.onSpeakStart()
        assertEquals(Long.MAX_VALUE, g.waitMs(3_000))
    }

    @Test fun `pre-roll ring keeps the newest frames in order`() {
        val r = PreRollRing(3)
        for (i in 1..5) r.push(shortArrayOf(i.toShort()))
        assertEquals(listOf<Short>(3, 4, 5), r.drain().map { it[0] })
        assertEquals(0, r.size)
    }

    @Test fun `one command per tap unless Jarvis asked a question or continuous is on`() {
        assertFalse(TurnPolicy.keepListening(false, "باشه، زنگ ساعت هفت تنظیم شد."))
        assertTrue(TurnPolicy.keepListening(false, "به کی پیام بدم؟"))
        assertTrue(TurnPolicy.keepListening(false, "Which one?"))
        assertTrue(TurnPolicy.keepListening(false, "x", waitingForUser = true))
        assertTrue(TurnPolicy.keepListening(true, "باشه."))
    }
}

/** The device and the server must agree on what is speech (see server/test/stt-vad.test.js). */
class QuietSpeechTest {
    @Test fun `quiet speech from the A15 mic is detected on the device`() {
        // VOICE_RECOGNITION has no AGC on One UI: normal speech can be ~250-300 RMS.
        val rnd = Random(3)
        val pcm = ShortArray(16 * 300) { rnd.nextInt(-40, 41).toShort() } +
            ShortArray(16 * 1000) { i -> (400 * sin(2 * PI * 200 * i / 16000.0)).toInt().toShort() } +
            ShortArray(16 * 1200) { rnd.nextInt(-40, 41).toShort() }
        val e = Endpointer(endSilenceMs = 900)
        val evs = mutableListOf<Endpointer.Event>()
        var i = 0
        while (i + e.frameSamples <= pcm.size) { e.offer(pcm.copyOfRange(i, i + e.frameSamples)).takeIf { it != Endpointer.Event.NONE }?.let { evs += it }; i += e.frameSamples }
        assertEquals(listOf(Endpointer.Event.SPEECH_START, Endpointer.Event.END), evs)
    }
}
