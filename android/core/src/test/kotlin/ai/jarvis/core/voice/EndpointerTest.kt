package ai.jarvis.core.voice

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EndpointerTest {
    private val rnd = Random(7)

    private fun noise(ms: Int, amp: Int = 60) = ShortArray(16 * ms) { (rnd.nextInt(-amp, amp + 1)).toShort() }
    private fun voice(ms: Int, amp: Double = 4000.0) = ShortArray(16 * ms) { i ->
        (amp * (0.6 + 0.4 * sin(2 * PI * 4 * i / 16000.0)) * sin(2 * PI * 180 * i / 16000.0) + rnd.nextInt(-60, 61)).toInt().toShort()
    }

    /** Streams [audio] in 20 ms frames; returns the first non-NONE events. */
    private fun run(e: Endpointer, vararg parts: ShortArray): List<Endpointer.Event> {
        val all = parts.fold(ShortArray(0)) { a, b -> a + b }
        val out = mutableListOf<Endpointer.Event>()
        var i = 0
        val f = e.frameSamples
        while (i + f <= all.size) {
            val ev = e.offer(all.copyOfRange(i, i + f))
            if (ev != Endpointer.Event.NONE) out += ev
            i += f
        }
        return out
    }

    @Test fun `speech then silence ends the utterance`() {
        val e = Endpointer(endSilenceMs = 800)
        val ev = run(e, noise(500), voice(1500), noise(1200))
        assertEquals(listOf(Endpointer.Event.SPEECH_START, Endpointer.Event.END), ev)
        assertTrue(e.speechMs in 1300..1700, "speechMs=${e.speechMs}")
    }

    @Test fun `only noise times out with no speech`() {
        val e = Endpointer(startTimeoutMs = 2000)
        assertEquals(listOf(Endpointer.Event.NO_SPEECH), run(e, noise(3000, amp = 150)))
    }

    @Test fun `loud steady background is learned as the floor`() {
        // A car / fan: constant hum well above the absolute minimum.
        val hum = ShortArray(16 * 3000) { i -> (900 * sin(2 * PI * 120 * i / 16000.0)).toInt().toShort() }
        val e = Endpointer(startTimeoutMs = 2500)
        assertEquals(listOf(Endpointer.Event.NO_SPEECH), run(e, hum))
    }

    @Test fun `a click is ignored and speech after it still counts`() {
        val e = Endpointer(endSilenceMs = 600)
        val ev = run(e, noise(400), voice(80), noise(900), voice(1000), noise(900))
        assertEquals(Endpointer.Event.END, ev.last())
        assertTrue(e.speechMs >= 900)
    }

    @Test fun `talking forever hits the max`() {
        val e = Endpointer(maxMs = 3000)
        assertEquals(Endpointer.Event.MAX, run(e, noise(300), voice(4000)).last())
    }

    @Test fun `user starting to talk immediately is still detected`() {
        val e = Endpointer(endSilenceMs = 700)
        val ev = run(e, voice(1200), noise(1000))
        assertEquals(Endpointer.Event.END, ev.last())
    }

    @Test fun `wav encode decode round trip`() {
        val pcm = ShortArray(321) { (it * 97 - 15000).toShort() }
        val wav = Wav.encode(pcm, sampleRate = 16000)
        assertEquals(44 + 642, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        val (back, rate) = Wav.decode(wav)
        assertEquals(16000, rate)
        assertTrue(back.contentEquals(pcm))
    }
}
