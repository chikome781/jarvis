package ai.jarvis.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.jarvis.app.conversation.VoiceSession.Phase

/**
 * v3.1 — the animated orb that shows what Jarvis is doing:
 * idle (slow breathing), listening (follows the microphone level),
 * thinking (rotating light), speaking (pulse), acting (spinning ring).
 */
@Composable
fun Orb(phase: Phase, level: Float, size: Dp = 96.dp, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "orb")
    val breathe by t.animateFloat(
        0.94f, 1.0f, infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe",
    )
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "spin")
    val pulse by t.animateFloat(
        0.92f, 1.06f, infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse",
    )
    val lvl by animateFloatAsState(level.coerceIn(0f, 1f), tween(90), label = "lvl")

    val scale = when (phase) {
        Phase.LISTENING -> 0.92f + lvl * 0.22f
        Phase.SPEAKING, Phase.GREETING -> pulse
        Phase.THINKING -> 0.96f
        Phase.ACTING -> 0.94f
        else -> breathe
    }
    val (c1, c2, c3) = when (phase) {
        Phase.LISTENING -> Triple(Color(0xFF7CA0FF), Color(0xFF4FD1C5), Color(0xFF2B3A67))
        Phase.THINKING -> Triple(Color(0xFFB794F4), Color(0xFF7CA0FF), Color(0xFF2A2350))
        Phase.SPEAKING, Phase.GREETING -> Triple(Color(0xFF63B3ED), Color(0xFF9F7AEA), Color(0xFF1F2A4D))
        Phase.ACTING -> Triple(Color(0xFFF6AD55), Color(0xFF7CA0FF), Color(0xFF2D2A3A))
        else -> Triple(Color(0xFF8FA8FF), Color(0xFF6B7FD7), Color(0xFF232A45))
    }

    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        // Soft glow.
        drawCircle(
            Brush.radialGradient(listOf(c1.copy(alpha = 0.28f), Color.Transparent), center, r * 1.0f),
            radius = r, center = center,
        )
        val core = r * 0.72f * scale
        rotate(if (phase == Phase.THINKING || phase == Phase.ACTING) spin else spin * 0.25f, center) {
            drawCircle(
                Brush.linearGradient(listOf(c1, c2, c3), Offset(center.x - core, center.y - core), Offset(center.x + core, center.y + core)),
                radius = core, center = center,
            )
        }
        // Highlight.
        drawCircle(
            Brush.radialGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent), Offset(center.x - core * 0.35f, center.y - core * 0.4f), core * 0.8f),
            radius = core, center = center,
        )
        if (phase == Phase.ACTING || phase == Phase.THINKING) {
            rotate(spin, center) {
                drawArc(
                    Brush.sweepGradient(listOf(Color.Transparent, c1, Color.Transparent), center),
                    startAngle = 0f, sweepAngle = 300f, useCenter = false,
                    topLeft = Offset(center.x - r * 0.9f, center.y - r * 0.9f),
                    size = androidx.compose.ui.geometry.Size(r * 1.8f, r * 1.8f),
                    style = Stroke(width = r * 0.06f),
                )
            }
        }
    }
}
