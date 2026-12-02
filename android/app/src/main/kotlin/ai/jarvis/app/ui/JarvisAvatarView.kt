package ai.jarvis.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import ai.jarvis.app.conversation.VoiceSession.Phase
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class JarvisAvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var phase: Phase = Phase.OFF
    private var targetListen: Float = 0f
    private var targetSpeech: Float = 0f

    private var lastFrameMs: Long = 0L
    private var elapsed: Float = 0f
    private var smoothListen: Float = 0f
    private var smoothSpeech: Float = 0f
    private var mouthOpen: Float = 0f
    private var mouthWidth: Float = 1f
    private var nextBlinkAt: Float = 2.6f
    private var blinkTimer: Float = -1f
    private var blinkClose: Float = 0f
    private var attached: Boolean = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val headFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val headGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val headRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val circuitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val eyeSocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val irisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pupilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.rgb(3, 12, 24) }
    private val catchlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(235, 235, 252, 255) }
    private val browPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val nosePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val mouthCavityPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val teethPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val lipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    private val headPath = Path()
    private val neckPath = Path()
    private val mouthPath = Path()
    private val lipUpperPath = Path()
    private val lipLowerPath = Path()
    private val eyePathL = Path()
    private val eyePathR = Path()
    private val circuitPath = Path()
    private val rect = RectF()

    private var cachedR = -1f
    private var cachedCx = 0f
    private var cachedCy = 0f

    fun updateState(phase: Phase, listenLevel: Float, speechLevel: Float) {
        this.phase = phase
        this.targetListen = listenLevel.coerceIn(0f, 1f)
        this.targetSpeech = speechLevel.coerceIn(0f, 1f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        lastFrameMs = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        attached = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs) / 1000f).coerceIn(0.004f, 0.05f)
        lastFrameMs = now
        elapsed += dt

        val kFast = 1f - kotlin.math.exp((-18f * dt).toDouble()).toFloat()
        val kMed = 1f - kotlin.math.exp((-8f * dt).toDouble()).toFloat()
        smoothListen += (targetListen - smoothListen) * kFast
        smoothSpeech += (targetSpeech - smoothSpeech) * kFast

        val speakingActive = phase == Phase.SPEAKING || phase == Phase.GREETING || smoothSpeech > 0.05f
        val targetOpen = if (speakingActive) {
            val syll = 0.72f + 0.28f * sin(elapsed * 18.5f)
            (smoothSpeech * syll * 1.15f).coerceIn(0f, 1f)
        } else 0f
        mouthOpen += (targetOpen - mouthOpen) * kFast

        val targetWidth = if (speakingActive) {
            0.82f + 0.30f * sin(elapsed * 9.3f + 0.8f)
        } else 1.0f
        mouthWidth += (targetWidth - mouthWidth) * kMed

        if (blinkTimer >= 0f) {
            blinkTimer += dt
            val dur = 0.16f
            if (blinkTimer >= dur) {
                blinkTimer = -1f
                blinkClose = 0f
                nextBlinkAt = elapsed + 2.6f + ((now % 2200L) / 1000f)
            } else {
                val p = blinkTimer / dur
                blinkClose = sin(p * Math.PI).toFloat()
            }
        } else if (elapsed >= nextBlinkAt) {
            blinkTimer = 0f
        }

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 2f || h <= 2f) return

        bgPaint.color = Color.BLACK
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val unit = min(w, h * 0.92f)
        val headR = unit * 0.31f
        val cx = w * 0.5f
        val cy = h * 0.44f

        val (cBright, cMid, cDeep) = when (phase) {
            Phase.LISTENING -> Triple(Color.rgb(90, 248, 255), Color.rgb(34, 211, 238), Color.rgb(8, 52, 82))
            Phase.THINKING -> Triple(Color.rgb(176, 148, 255), Color.rgb(94, 155, 255), Color.rgb(24, 26, 68))
            Phase.ACTING -> Triple(Color.rgb(255, 198, 92), Color.rgb(79, 156, 255), Color.rgb(42, 32, 22))
            Phase.SPEAKING, Phase.GREETING -> Triple(Color.rgb(120, 246, 255), Color.rgb(56, 189, 248), Color.rgb(10, 44, 82))
            else -> Triple(Color.rgb(72, 212, 245), Color.rgb(45, 130, 220), Color.rgb(8, 28, 54))
        }

        val auraPulse = when (phase) {
            Phase.LISTENING -> 0.45f + smoothListen * 0.45f
            Phase.SPEAKING, Phase.GREETING -> 0.42f + mouthOpen * 0.35f
            Phase.THINKING, Phase.ACTING -> 0.42f + 0.14f * sin(elapsed * 3.5f)
            else -> 0.26f + 0.06f * sin(elapsed * 1.8f)
        }

        auraPaint.shader = RadialGradient(
            cx, cy, headR * 1.9f,
            intArrayOf(
                Color.argb((auraPulse * 115).toInt().coerceIn(0, 255), Color.red(cMid), Color.green(cMid), Color.blue(cMid)),
                Color.argb((auraPulse * 42).toInt().coerceIn(0, 255), Color.red(cDeep), Color.green(cDeep), Color.blue(cDeep)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, headR * 1.9f, auraPaint)

        val platY = cy + headR * 1.38f
        val platRx = headR * (1.06f + smoothListen * 0.08f)
        val platRy = headR * 0.19f
        ringPaint.strokeWidth = max(1.2f, headR * 0.022f)
        ringPaint.color = Color.argb(120, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        rect.set(cx - platRx, platY - platRy, cx + platRx, platY + platRy)
        canvas.drawOval(rect, ringPaint)
        ringPaint.strokeWidth = max(1f, headR * 0.014f)
        ringPaint.color = Color.argb(65, Color.red(cMid), Color.green(cMid), Color.blue(cMid))
        rect.set(cx - platRx * 1.24f, platY - platRy * 1.25f, cx + platRx * 1.24f, platY + platRy * 1.25f)
        canvas.drawOval(rect, ringPaint)

        if (abs(cachedR - headR) > 0.5f || abs(cachedCx - cx) > 0.5f || abs(cachedCy - cy) > 0.5f) {
            rebuildGeometry(cx, cy, headR)
        }

        val bobY = sin(elapsed * 1.9f) * headR * 0.022f - mouthOpen * headR * 0.018f
        val tiltDeg = when (phase) {
            Phase.LISTENING -> 2.2f * sin(elapsed * 1.4f) - smoothListen * 2.5f
            Phase.SPEAKING, Phase.GREETING -> 1.8f * sin(elapsed * 3.1f)
            Phase.THINKING -> -3.0f + 1.2f * sin(elapsed * 1.6f)
            else -> 1.0f * sin(elapsed * 0.9f)
        }

        canvas.save()
        canvas.translate(0f, bobY)
        canvas.rotate(tiltDeg, cx, cy)

        headFillPaint.shader = LinearGradient(
            cx, cy + headR * 0.65f, cx, platY,
            intArrayOf(
                Color.argb(185, Color.red(cDeep), Color.green(cDeep), Color.blue(cDeep)),
                Color.argb(70, Color.red(cMid), Color.green(cMid), Color.blue(cMid)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(neckPath, headFillPaint)

        headFillPaint.shader = RadialGradient(
            cx - headR * 0.14f, cy - headR * 0.22f, headR * 1.35f,
            intArrayOf(
                Color.rgb(18, 48, 78),
                Color.rgb(9, 24, 44),
                Color.rgb(4, 10, 22),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(headPath, headFillPaint)

        headGlowPaint.color = Color.argb(75, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        headGlowPaint.strokeWidth = max(3f, headR * 0.075f)
        canvas.drawPath(headPath, headGlowPaint)

        headRimPaint.color = Color.argb(225, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        headRimPaint.strokeWidth = max(1.4f, headR * 0.028f)
        canvas.drawPath(headPath, headRimPaint)

        canvas.save()
        canvas.clipPath(headPath)
        drawNeuralDetails(canvas, cx, cy, headR, cBright, cMid)
        canvas.restore()

        val nodeY = cy - headR * 0.56f
        val nodeR = headR * 0.115f
        ringPaint.strokeWidth = max(1.2f, headR * 0.020f)
        ringPaint.color = Color.argb(if (phase == Phase.THINKING) 220 else 130, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        canvas.drawCircle(cx, nodeY, nodeR, ringPaint)
        if (phase == Phase.THINKING || phase == Phase.ACTING) {
            canvas.save()
            canvas.rotate(elapsed * 160f, cx, nodeY)
            rect.set(cx - nodeR * 1.45f, nodeY - nodeR * 1.45f, cx + nodeR * 1.45f, nodeY + nodeR * 1.45f)
            canvas.drawArc(rect, 0f, 110f, false, ringPaint)
            canvas.drawArc(rect, 180f, 110f, false, ringPaint)
            canvas.restore()
        }

        drawEyesAndBrows(canvas, cx, cy, headR, cBright, cMid)
        drawNose(canvas, cx, cy, headR, cBright)
        drawMouth(canvas, cx, cy, headR, cBright, cMid)

        canvas.restore()

        if (attached) postInvalidateOnAnimation()
    }

    private fun rebuildGeometry(cx: Float, cy: Float, r: Float) {
        cachedR = r; cachedCx = cx; cachedCy = cy

        headPath.reset()
        headPath.moveTo(cx, cy - r * 1.02f)
        headPath.cubicTo(
            cx + r * 0.62f, cy - r * 1.02f,
            cx + r * 0.88f, cy - r * 0.52f,
            cx + r * 0.83f, cy + r * 0.02f,
        )
        headPath.cubicTo(
            cx + r * 0.80f, cy + r * 0.42f,
            cx + r * 0.60f, cy + r * 0.78f,
            cx + r * 0.24f, cy + r * 0.96f,
        )
        headPath.cubicTo(
            cx + r * 0.10f, cy + r * 1.03f,
            cx - r * 0.10f, cy + r * 1.03f,
            cx - r * 0.24f, cy + r * 0.96f,
        )
        headPath.cubicTo(
            cx - r * 0.60f, cy + r * 0.78f,
            cx - r * 0.80f, cy + r * 0.42f,
            cx - r * 0.83f, cy + r * 0.02f,
        )
        headPath.cubicTo(
            cx - r * 0.88f, cy - r * 0.52f,
            cx - r * 0.62f, cy - r * 1.02f,
            cx, cy - r * 1.02f,
        )
        headPath.close()

        neckPath.reset()
        neckPath.moveTo(cx - r * 0.34f, cy + r * 0.78f)
        neckPath.lineTo(cx - r * 0.42f, cy + r * 1.24f)
        neckPath.quadraticTo(cx - r * 0.76f, cy + r * 1.32f, cx - r * 0.88f, cy + r * 1.38f)
        neckPath.lineTo(cx + r * 0.88f, cy + r * 1.38f)
        neckPath.quadraticTo(cx + r * 0.76f, cy + r * 1.32f, cx + r * 0.42f, cy + r * 1.24f)
        neckPath.lineTo(cx + r * 0.34f, cy + r * 0.78f)
        neckPath.close()
    }

    private fun drawNeuralDetails(canvas: Canvas, cx: Float, cy: Float, r: Float, cBright: Int, cMid: Int) {
        circuitPaint.color = Color.argb(65, Color.red(cMid), Color.green(cMid), Color.blue(cMid))
        circuitPaint.strokeWidth = max(0.8f, r * 0.012f)
        for (dir in floatArrayOf(-1f, 1f)) {
            circuitPath.reset()
            circuitPath.moveTo(cx + dir * r * 0.76f, cy - r * 0.24f)
            circuitPath.lineTo(cx + dir * r * 0.56f, cy - r * 0.02f)
            circuitPath.lineTo(cx + dir * r * 0.52f, cy + r * 0.30f)
            circuitPath.lineTo(cx + dir * r * 0.30f, cy + r * 0.56f)
            canvas.drawPath(circuitPath, circuitPaint)

            circuitPath.reset()
            circuitPath.moveTo(cx + dir * r * 0.68f, cy + r * 0.14f)
            circuitPath.lineTo(cx + dir * r * 0.46f, cy + r * 0.38f)
            canvas.drawPath(circuitPath, circuitPaint)
        }
        val shimmer = 0.65f + 0.35f * sin(elapsed * 2.4f)
        nodePaint.color = Color.argb((150 * shimmer).toInt(), Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        val nr = max(1.3f, r * 0.022f)
        for (dir in floatArrayOf(-1f, 1f)) {
            canvas.drawCircle(cx + dir * r * 0.56f, cy - r * 0.02f, nr, nodePaint)
            canvas.drawCircle(cx + dir * r * 0.52f, cy + r * 0.30f, nr, nodePaint)
            canvas.drawCircle(cx + dir * r * 0.30f, cy + r * 0.56f, nr * 0.9f, nodePaint)
        }
    }

    private fun drawEyesAndBrows(canvas: Canvas, cx: Float, cy: Float, r: Float, cBright: Int, cMid: Int) {
        val eyeY = cy - r * 0.11f
        val eyeDx = r * 0.31f
        val eyeW = r * 0.19f
        val eyeH = r * 0.115f * (1f - blinkClose * 0.94f)

        val gazeX = when (phase) {
            Phase.THINKING -> r * 0.032f * sin(elapsed * 1.4f + 0.4f)
            else -> r * 0.012f * sin(elapsed * 0.7f)
        }
        val gazeY = when (phase) {
            Phase.THINKING -> -r * 0.022f
            else -> 0f
        }

        val browLift = when (phase) {
            Phase.LISTENING, Phase.GREETING -> -r * 0.030f - smoothListen * r * 0.02f
            Phase.THINKING -> -r * 0.010f
            else -> 0f
        }
        val browTilt = if (phase == Phase.THINKING || phase == Phase.ACTING) r * 0.022f else 0f

        browPaint.color = Color.argb(190, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        browPaint.strokeWidth = max(1.6f, r * 0.030f)

        for (i in 0..1) {
            val dir = if (i == 0) -1f else 1f
            val ex = cx + dir * eyeDx
            val bPath = if (i == 0) eyePathL else eyePathR
            bPath.reset()
            bPath.moveTo(ex - dir * eyeW * 0.92f, eyeY - r * 0.19f + browLift + browTilt * 0.3f)
            bPath.quadraticTo(
                ex, eyeY - r * 0.25f + browLift,
                ex + dir * eyeW * 0.95f, eyeY - r * 0.18f + browLift - browTilt,
            )
            canvas.drawPath(bPath, browPaint)

            eyeSocketPaint.color = Color.rgb(3, 10, 22)
            bPath.reset()
            bPath.moveTo(ex - eyeW, eyeY)
            bPath.quadraticTo(ex, eyeY - eyeH * 1.35f, ex + eyeW, eyeY)
            bPath.quadraticTo(ex, eyeY + eyeH * 1.15f, ex - eyeW, eyeY)
            bPath.close()
            canvas.drawPath(bPath, eyeSocketPaint)

            if (blinkClose < 0.88f) {
                canvas.save()
                canvas.clipPath(bPath)
                val irisR = r * 0.088f
                val ix = ex + gazeX
                val iy = eyeY + gazeY
                irisPaint.shader = RadialGradient(
                    ix, iy, irisR,
                    intArrayOf(Color.WHITE, cBright, cMid, Color.rgb(6, 40, 80)),
                    floatArrayOf(0f, 0.32f, 0.72f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(ix, iy, irisR, irisPaint)
                canvas.drawCircle(ix, iy, irisR * 0.34f, pupilPaint)
                canvas.drawCircle(ix - irisR * 0.32f, iy - irisR * 0.32f, irisR * 0.22f, catchlightPaint)
                canvas.restore()
            }

            circuitPaint.color = Color.argb(185, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
            circuitPaint.strokeWidth = max(1.1f, r * 0.018f)
            canvas.drawPath(bPath, circuitPaint)
        }
    }

    private fun drawNose(canvas: Canvas, cx: Float, cy: Float, r: Float, cBright: Int) {
        nosePaint.color = Color.argb(115, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        nosePaint.strokeWidth = max(1.1f, r * 0.018f)
        circuitPath.reset()
        circuitPath.moveTo(cx - r * 0.032f, cy - r * 0.06f)
        circuitPath.lineTo(cx - r * 0.048f, cy + r * 0.19f)
        circuitPath.quadraticTo(cx, cy + r * 0.24f, cx + r * 0.048f, cy + r * 0.19f)
        circuitPath.lineTo(cx + r * 0.032f, cy - r * 0.06f)
        canvas.drawPath(circuitPath, nosePaint)
    }

    private fun drawMouth(canvas: Canvas, cx: Float, cy: Float, r: Float, cBright: Int, cMid: Int) {
        val my = cy + r * 0.44f + mouthOpen * r * 0.025f
        val halfW = r * 0.24f * mouthWidth
        val openH = r * (0.012f + mouthOpen * 0.165f)
        val bowDip = r * 0.020f
        val lipThick = max(1.5f, r * 0.028f)

        if (mouthOpen > 0.06f) {
            mouthPath.reset()
            mouthPath.moveTo(cx - halfW, my)
            mouthPath.cubicTo(
                cx - halfW * 0.45f, my - bowDip - openH * 0.35f,
                cx + halfW * 0.45f, my - bowDip - openH * 0.35f,
                cx + halfW, my,
            )
            mouthPath.cubicTo(
                cx + halfW * 0.55f, my + openH * 1.15f,
                cx - halfW * 0.55f, my + openH * 1.15f,
                cx - halfW, my,
            )
            mouthPath.close()

            mouthCavityPaint.shader = RadialGradient(
                cx, my + openH * 0.25f, max(halfW, openH),
                intArrayOf(
                    Color.argb((195 * mouthOpen).toInt().coerceIn(20, 220), Color.red(cBright), Color.green(cBright), Color.blue(cBright)),
                    Color.rgb(4, 12, 26),
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(mouthPath, mouthCavityPaint)

            if (mouthOpen > 0.22f) {
                canvas.save()
                canvas.clipPath(mouthPath)
                teethPaint.color = Color.argb((165 * mouthOpen).toInt().coerceIn(0, 180), 210, 248, 255)
                rect.set(cx - halfW * 0.65f, my - openH * 0.4f, cx + halfW * 0.65f, my + openH * 0.22f)
                canvas.drawRoundRect(rect, r * 0.04f, r * 0.04f, teethPaint)
                canvas.restore()
            }
        }

        lipUpperPath.reset()
        lipUpperPath.moveTo(cx - halfW, my)
        lipUpperPath.cubicTo(
            cx - halfW * 0.45f, my - bowDip * 1.4f - openH * 0.32f,
            cx - halfW * 0.14f, my - bowDip * 1.8f - openH * 0.35f,
            cx, my - bowDip * 0.45f - openH * 0.22f,
        )
        lipUpperPath.cubicTo(
            cx + halfW * 0.14f, my - bowDip * 1.8f - openH * 0.35f,
            cx + halfW * 0.45f, my - bowDip * 1.4f - openH * 0.32f,
            cx + halfW, my,
        )

        lipLowerPath.reset()
        lipLowerPath.moveTo(cx - halfW * 0.94f, my + r * 0.008f)
        lipLowerPath.cubicTo(
            cx - halfW * 0.48f, my + r * 0.055f + openH * 1.15f,
            cx + halfW * 0.48f, my + r * 0.055f + openH * 1.15f,
            cx + halfW * 0.94f, my + r * 0.008f,
        )

        lipPaint.strokeWidth = lipThick
        lipPaint.color = Color.argb(235, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        canvas.drawPath(lipUpperPath, lipPaint)
        lipPaint.strokeWidth = lipThick * 1.1f
        lipPaint.color = Color.argb(190, Color.red(cMid), Color.green(cMid), Color.blue(cMid))
        canvas.drawPath(lipLowerPath, lipPaint)
    }
}
