package ai.jarvis.core.holo

import kotlin.test.Test
import kotlin.test.assertTrue

class HoloAnimatorTest {

    @Test
    fun `eyes start open`() {
        val anim = HoloAnimator()
        val pose = anim.advance(0f, HoloMood.IDLE, 0f)
        assertTrue(pose.eyeOpen > 0.9f, "eyes should start open, got ${pose.eyeOpen}")
    }

    @Test
    fun `blinks periodically and reopens`() {
        val anim = HoloAnimator(blinkIntervalSeconds = 1f, blinkDurationSeconds = 0.1f)
        var sawClosed = false
        var sawOpenAfterBlink = false
        val dt = 0.01f
        var t = 0f
        while (t < 3f) {
            val pose = anim.advance(dt, HoloMood.IDLE, 0f)
            if (pose.eyeOpen < 0.3f) sawClosed = true
            if (sawClosed && t > 1.2f && pose.eyeOpen > 0.9f) sawOpenAfterBlink = true
            t += dt
        }
        assertTrue(sawClosed, "animator should close the eyes at least once over 3s with a 1s blink interval")
        assertTrue(sawOpenAfterBlink, "eyes should reopen after a blink")
    }

    @Test
    fun `mouth stays closed when not speaking regardless of audio level`() {
        val anim = HoloAnimator()
        var maxMouth = 0f
        var t = 0f
        while (t < 1f) {
            val pose = anim.advance(0.016f, HoloMood.LISTENING, 0.9f)
            maxMouth = maxOf(maxMouth, pose.mouthOpen)
            t += 0.016f
        }
        assertTrue(maxMouth < 0.05f, "mouth should stay closed outside SPEAKING mood, got $maxMouth")
    }

    @Test
    fun `mouth opens with audio level while speaking`() {
        val anim = HoloAnimator()
        var maxMouth = 0f
        var t = 0f
        while (t < 1f) {
            val pose = anim.advance(0.016f, HoloMood.SPEAKING, 0.9f)
            maxMouth = maxOf(maxMouth, pose.mouthOpen)
            t += 0.016f
        }
        assertTrue(maxMouth > 0.3f, "mouth should open while speaking with high audio level, got $maxMouth")
    }

    @Test
    fun `mouth closes again when audio level drops after speaking`() {
        val anim = HoloAnimator()
        var t = 0f
        while (t < 0.5f) { anim.advance(0.016f, HoloMood.SPEAKING, 1f); t += 0.016f }
        var pose = HoloPose(1f, 1f, 0f, 0f, 0f)
        t = 0f
        while (t < 1f) { pose = anim.advance(0.016f, HoloMood.SPEAKING, 0f); t += 0.016f }
        assertTrue(pose.mouthOpen < 0.05f, "mouth should settle closed once audio level drops to 0, got ${pose.mouthOpen}")
    }

    @Test
    fun `large dt does not produce NaN or explode the pose`() {
        val anim = HoloAnimator()
        val pose = anim.advance(5f, HoloMood.THINKING, 1f)
        assertTrue(!pose.eyeOpen.isNaN() && !pose.mouthOpen.isNaN())
        assertTrue(pose.eyeOpen in 0f..1f)
        assertTrue(pose.mouthOpen in 0f..1f)
    }
}
