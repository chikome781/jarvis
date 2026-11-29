package ai.jarvis.core.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Enrollment ("say Hey Jarvis 5 times") on real clips: five takes of a
 * Persian-accented «هی جارویس» (Gemini TTS, voice Charon) build the profile;
 * a sixth take must wake, Persian sentences (one starting with «هی جواد»,
 * one with «جارو…») must not.
 */
class WakeProfileTest {
    private fun res(name: String): ByteArray = javaClass.getResourceAsStream("/wake/$name")!!.use { it.readBytes() }
    private fun detector() = WakeWordDetector(res("melspectrogram.onnx"), res("embedding_model.onnx"), res("hey_jarvis_v0.1.onnx"))
    private fun pcm(name: String) = Wav.decode(res(name)).first

    /** Streams a clip (with silence around it) and asks the personal profile at every chunk. */
    private fun wakes(d: WakeWordDetector, p: WakeProfile, clip: ShortArray): Pair<Boolean, Float> {
        d.reset()
        val audio = ShortArray(16000) + clip + ShortArray(16000)
        val trigger = WakeTrigger(threshold = 0.5f)
        var woke = false
        var best = 0f
        var bestSim = 0f
        var i = 0
        val c = ShortArray(WakeWordDetector.CHUNK)
        while (i + c.size <= audio.size) {
            System.arraycopy(audio, i, c, 0, c.size)
            val s = d.processChunk(c)
            if (s > best) { best = s; bestSim = p.similarity(d.embeddingSummary()) }
            if (trigger.offerPersonal(s, p) { d.embeddingSummary() }) woke = true
            i += c.size
        }
        println("  clip best=%.3f sim@best=%.3f woke=%s".format(best, bestSim, woke))
        return woke to best
    }

    @Test fun `enroll five takes then detect a new take and reject persian sentences`() {
        detector().use { d ->
            val takes = (1..5).map { assertNotNull(WakeProfile.analyzeTake(d, pcm("enroll/fa_e$it.wav")), "take $it") }
            println("take scores: " + takes.joinToString { "%.3f".format(it.bestScore) })
            val p = WakeProfile.build(takes, 0.5f)
            println("profile: scoreThr=${p.scoreThreshold} simThr=${p.simThreshold}")
            val pos = wakes(d, p, pcm("enroll/fa_t1.wav"))
            val other = wakes(d, p, pcm("enroll/fa_t2.wav"))
            val negs = listOf("enroll/fa_n1.wav", "enroll/fa_n2.wav", "enroll/fa_n3.wav", "persian_speech.wav").associateWith { wakes(d, p, pcm(it)) }
            println("new take: $pos  other voice: $other  negatives: $negs")
            assertTrue(pos.first, "a new take of the enrolled phrase must wake")
            negs.forEach { (k, v) -> assertTrue(!v.first, "$k must not wake") }
            // Round trip through Settings storage.
            val back = assertNotNull(WakeProfile.parse(p.serialize()))
            assertEquals(p.templates.size, back.templates.size)
            assertEquals(p.simThreshold, back.simThreshold, 1e-4f)
        }
    }

    @Test fun `silence is not a take and garbage profiles do not parse`() {
        detector().use { d -> assertNull(WakeProfile.analyzeTake(d, ShortArray(16000 * 2))) }
        assertNull(WakeProfile.parse("v1;0.2"))
        assertNull(WakeProfile.parse("nonsense"))
        assertNull(WakeProfile.parse(null))
    }
}
