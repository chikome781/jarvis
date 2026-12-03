package ai.jarvis.core.holo

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure animation state for the holographic head: how much the eyes are open
 * (for blinking) and how much the jaw/lips are open (for lip-sync), plus the
 * yaw/pitch/roll "breathing" pose. Pure Kotlin + unit tested so the timing
 * logic (blink interval, mouth responsiveness) is verified without needing a
 * device; [ai.jarvis.app.ui.JarvisAvatarView] feeds the result into the 3D
 * projection + Canvas drawing every frame.
 */
enum class HoloMood {
    IDLE, LISTENING, THINKING, SPEAKING, ACTING,
}

data class HoloPose(
    /** 0f = fully closed, 1f = fully open. */
    val eyeOpen: Float,
    /** 0f = closed mouth, 1f = fully open. */
    val mouthOpen: Float,
    val yawRad: Float,
    val pitchRad: Float,
    val rollRad: Float,
)

/**
 * Stateful animator: call [advance] once per frame with the elapsed delta
 * time and the latest mood/audio level, get back the current [HoloPose].
 * Blinking runs on its own internal clock (~every 3.5s, per the hologram
 * spec) independent of the caller.
 */
class HoloAnimator(
    private val blinkIntervalSeconds: Float = 3.5f,
    private val blinkDurationSeconds: Float = 0.18f,
) {
    private var elapsed = 0f
    private var nextBlinkAt = blinkIntervalSeconds
    private var smoothMouth = 0f
    private var smoothLevel = 0f

    fun advance(dt: Float, mood: HoloMood, audioLevel: Float): HoloPose {
        val clampedDt = dt.coerceIn(0f, 0.1f)
        elapsed += clampedDt

        if (elapsed >= nextBlinkAt) {
            // Schedule the next blink relative to when this one started, so
            // a long frame hitch cannot cause two blinks to fire back to back.
            nextBlinkAt += blinkIntervalSeconds
        }
        val sinceBlinkStart = elapsed - (nextBlinkAt - blinkIntervalSeconds)
        val eyeOpen = if (sinceBlinkStart in 0f..blinkDurationSeconds) {
            // Quick close-then-open curve across the blink window.
            val t = sinceBlinkStart / blinkDurationSeconds
            1f - sin((t * Math.PI).toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }

        val level = audioLevel.coerceIn(0f, 1f)
        smoothLevel += (level - smoothLevel) * min(1f, clampedDt * 18f)
        val targetMouth = if (mood == HoloMood.SPEAKING) {
            val syllable = 0.65f + 0.35f * sin(elapsed * 16f)
            (smoothLevel * syllable * 1.2f).coerceIn(0f, 1f)
        } else {
            0f
        }
        smoothMouth += (targetMouth - smoothMouth) * min(1f, clampedDt * 18f)

        val yaw = when (mood) {
            HoloMood.LISTENING -> 0.05f * sin(elapsed * 1.2f)
            HoloMood.THINKING -> 0.10f * sin(elapsed * 0.5f)
            HoloMood.SPEAKING -> 0.04f * sin(elapsed * 2.1f)
            HoloMood.ACTING -> 0.08f * sin(elapsed * 0.9f)
            HoloMood.IDLE -> 0.03f * sin(elapsed * 0.6f)
        }
        val pitch = when (mood) {
            HoloMood.LISTENING -> 0.04f - 0.02f * sin(elapsed * 1.5f)
            HoloMood.THINKING -> -0.03f + 0.02f * sin(elapsed * 0.7f)
            else -> 0.015f * sin(elapsed * 0.8f)
        }
        val roll = when (mood) {
            HoloMood.SPEAKING -> 0.02f * sin(elapsed * 2.8f)
            else -> 0.01f * sin(elapsed * 0.5f)
        }

        return HoloPose(
            eyeOpen = eyeOpen,
            mouthOpen = smoothMouth,
            yawRad = yaw,
            pitchRad = pitch,
            rollRad = roll,
        )
    }
}

/** Clamp helper kept local so this file has no Android/graphics dependency. */
internal fun clamp01(v: Float): Float = max(0f, min(1f, v))
