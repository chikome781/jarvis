package ai.jarvis.core.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs the real openWakeWord ONNX models through the Kotlin port, on real
 * 16 kHz clips: two synthetic "Hey Jarvis!" voices (positives) and a Persian
 * sentence (negative). Audio is streamed in odd-sized pieces, as AudioRecord
 * delivers it, to exercise the chunking.
 */
class WakeWordDetectorTest {

    private fun res(name: String): ByteArray =
        javaClass.getResourceAsStream("/wake/$name")!!.use { it.readBytes() }

    private fun detector() = WakeWordDetector(
        res("melspectrogram.onnx"), res("embedding_model.onnx"), res("hey_jarvis_v0.1.onnx"),
    )

    private fun pcm(name: String): ShortArray {
        val bytes = res(name)
        val bb = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray((bytes.size - 44) / 2) { bb.short }
    }

    private fun maxScore(d: WakeWordDetector, audio: ShortArray, piece: Int = 1000): Float {
        var best = 0f
        var i = 0
        while (i < audio.size) {
            val n = minOf(piece, audio.size - i)
            best = maxOf(best, d.accept(audio, i, n))
            i += n
        }
        return best
    }

    @Test
    fun `hey jarvis is detected and persian speech is not`() {
        detector().use { d ->
            val a = maxScore(d, pcm("hey_jarvis_charon.wav"))
            d.reset()
            val b = maxScore(d, pcm("hey_jarvis_puck.wav"), piece = 777)
            d.reset()
            val n = maxScore(d, pcm("persian_speech.wav"))
            println("scores: charon=$a puck=$b persian=$n")
            assertTrue(a > 0.5f, "charon $a")
            assertTrue(b > 0.5f, "puck $b")
            assertTrue(n < 0.2f, "negative $n")
        }
    }

    @Test
    fun `silence never triggers and warm-up returns zero`() {
        detector().use { d ->
            assertEquals(0f, d.processChunk(ShortArray(WakeWordDetector.CHUNK)))
            assertTrue(maxScore(d, ShortArray(16_000 * 3)) < 0.1f)
        }
    }

    @Test
    fun `trigger debounces and respects cooldown`() {
        val t = WakeTrigger(threshold = 0.5f, patience = 2, refractoryChunks = 3)
        assertEquals(false, t.offer(0.9f))
        assertEquals(true, t.offer(0.9f))
        assertEquals(false, t.offer(0.9f)) // cooldown
        assertEquals(false, t.offer(0.9f))
        assertEquals(false, t.offer(0.9f))
        assertEquals(false, t.offer(0.9f)) // streak restarts
        assertEquals(true, t.offer(0.9f))
        assertEquals(false, t.offer(-1f))
    }
}
