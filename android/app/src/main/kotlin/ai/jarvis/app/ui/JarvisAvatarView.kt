package ai.jarvis.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import ai.jarvis.app.R
import ai.jarvis.app.conversation.VoiceSession.Phase
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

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
    private var attached: Boolean = false

    private var holoBitmap: Bitmap? = null
    private var bitmapRect: RectF = RectF()
    private var vignettePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var ringPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private var scanlinePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var flarePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var mouthWavePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private var auraPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var vignettePath: Path = Path()
    private var mouthRect: RectF = RectF()

    private var cachedWidth = -1
    private var cachedHeight = -1

    private val eyeCenterYRatio = 0.38f
    private val mouthCenterYRatio = 0.68f
    private val headWidthRatio = 0.72f
    private val headHeightRatio = 0.88f

    init {
        loadHoloBitmap()
        initPaints()
    }

    private fun loadHoloBitmap() {
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inMutable = false
        }
        holoBitmap = BitmapFactory.decodeResource(resources, R.drawable.jarvis_holo_head, opts)
    }

    private fun initPaints() {
        scanlinePaint.shader = RadialGradient(0f, 0f, 1f,
            intArrayOf(Color.argb(35, 80, 240, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)

        flarePaint.style = Paint.Style.FILL
        flarePaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)

        mouthWavePaint.strokeWidth = 2.5f
        mouthWavePaint.color = Color.argb(255, 80, 255, 255)

        auraPaint.style = Paint.Style.FILL
        auraPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }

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
        holoBitmap = null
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
            val syll = 0.65f + 0.35f * sin(elapsed * 16.0f)
            (smoothSpeech * syll * 1.2f).coerceIn(0f, 1f)
        } else 0f
        mouthOpen += (targetOpen - mouthOpen) * kFast

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 2f || h <= 2f) return

        if (w != cachedWidth.toFloat() || h != cachedHeight.toFloat()) {
            cachedWidth = width
            cachedHeight = height
            rebuildGeometry(w, h)
        }

        canvas.drawColor(Color.BLACK)

        val (cBright, cMid, cDeep) = when (phase) {
            Phase.LISTENING -> Triple(Color.rgb(80, 255, 255), Color.rgb(30, 200, 230), Color.rgb(5, 40, 70))
            Phase.THINKING -> Triple(Color.rgb(180, 160, 255), Color.rgb(100, 160, 255), Color.rgb(20, 20, 60))
            Phase.ACTING -> Triple(Color.rgb(255, 200, 90), Color.rgb(90, 160, 255), Color.rgb(35, 25, 18))
            Phase.SPEAKING, Phase.GREETING -> Triple(Color.rgb(100, 255, 255), Color.rgb(50, 190, 250), Color.rgb(8, 38, 75))
            else -> Triple(Color.rgb(60, 220, 250), Color.rgb(40, 120, 210), Color.rgb(6, 22, 48))
        }

        val bobY = sin(elapsed * 1.6f) * bitmapRect.height() * 0.015f
        val breatheScale = 1f + 0.008f * sin(elapsed * 1.3f)
        val tiltDeg = when (phase) {
            Phase.LISTENING -> 1.5f * sin(elapsed * 1.2f) - smoothListen * 1.8f
            Phase.SPEAKING, Phase.GREETING -> 1.2f * sin(elapsed * 2.8f)
            Phase.THINKING -> -2.0f + 0.8f * sin(elapsed * 1.4f)
            else -> 0.6f * sin(elapsed * 0.8f)
        }

        canvas.save()
        canvas.translate(0f, bobY)
        canvas.scale(breatheScale, breatheScale, bitmapRect.centerX(), bitmapRect.centerY())
        canvas.rotate(tiltDeg, bitmapRect.centerX(), bitmapRect.centerY())

        drawHoloHead(canvas, cBright, cMid, cDeep)
        drawOrbitalRings(canvas, cBright, cMid)
        drawScanlines(canvas, cBright, cMid)
        drawEyeFlares(canvas, cBright, cMid)
        drawMouthWave(canvas, cBright, cMid)
        drawAudioAura(canvas, cBright, cMid)

        canvas.restore()

        if (attached) postInvalidateOnAnimation()
    }

    private fun rebuildGeometry(w: Float, h: Float) {
        val unit = min(w, h)
        val headW = unit * headWidthRatio
        val headH = unit * headHeightRatio
        val cx = w * 0.5f
        val cy = h * 0.44f

        bitmapRect.set(cx - headW * 0.5f, cy - headH * 0.5f, cx + headW * 0.5f, cy + headH * 0.5f)

        vignettePath.reset()
        vignettePath.addOval(bitmapRect, Path.Direction.CW)

        val eyeY = bitmapRect.top + bitmapRect.height() * eyeCenterYRatio
        val mouthY = bitmapRect.top + bitmapRect.height() * mouthCenterYRatio
        val mouthW = bitmapRect.width() * 0.35f
        val mouthH = bitmapRect.height() * 0.18f
        mouthRect.set(cx - mouthW * 0.5f, mouthY - mouthH * 0.5f, cx + mouthW * 0.5f, mouthY + mouthH * 0.5f)
    }

    private fun drawHoloHead(canvas: Canvas, cBright: Int, cMid: Int, cDeep: Int) {
        holoBitmap?.let { bmp ->
            val saveCount = canvas.saveLayer(bitmapRect, null, Canvas.ALL_SAVE_FLAG)
            canvas.clipPath(vignettePath)

            val vignetteShader = RadialGradient(
                bitmapRect.centerX(), bitmapRect.centerY(),
                bitmapRect.width() * 0.55f,
                intArrayOf(
                    Color.BLACK,
                    Color.argb(180, 0, 0, 0),
                    Color.argb(255, 0, 0, 0),
                ),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            vignettePaint.shader = vignetteShader

            canvas.drawBitmap(bmp, null, bitmapRect, null)
            canvas.drawPath(vignettePath, vignettePaint)
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawOrbitalRings(canvas: Canvas, cBright: Int, cMid: Int) {
        val cx = bitmapRect.centerX()
        val cy = bitmapRect.centerY()
        val baseR = bitmapRect.width() * 0.52f

        val ringCount = 5
        for (i in 0 until ringCount) {
            val phaseOffset = i * (2f * PI / ringCount)
            val radius = baseR * (1.08f + i * 0.06f)
            val thickness = max(1.2f, bitmapRect.width() * 0.008f)

            val speed = when (phase) {
                Phase.THINKING -> 0.85f
                Phase.SPEAKING, Phase.GREETING -> 0.7f
                Phase.LISTENING -> 0.25f
                else -> 0.12f
            }
            val alphaBase = when (phase) {
                Phase.THINKING -> 180
                Phase.SPEAKING, Phase.GREETING -> 160
                Phase.LISTENING -> 120 + (smoothListen * 60).toInt()
                else -> 70
            }
            val rotation = (elapsed * speed * 35f + phaseOffset * 57.3f).toFloat()

            canvas.save()
            canvas.rotate(rotation, cx, cy)

            val segments = 12
            for (s in 0 until segments) {
                val segmentAngle = 360f / segments
                val startAngle = (s * segmentAngle + sin(elapsed * 2.5f + phaseOffset + s * 0.5f) * 8f).toFloat()
                val sweep = (segmentAngle * (0.45f + 0.35f * sin(elapsed * 1.8f + phaseOffset + s * 0.3f))).toFloat()

                val alpha = (alphaBase * (0.6f + 0.4f * sin(elapsed * 3f + phaseOffset + s * 0.4f))).toInt().coerceIn(0, 255)
                val color = if (s % 3 == 0) cBright else cMid
                ringPaint.color = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
                ringPaint.strokeWidth = thickness * (0.8f + 0.4f * sin(elapsed * 2f + s * 0.2f)).toFloat()

                val rect = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
                canvas.drawArc(rect, startAngle, sweep, false, ringPaint)
            }
            canvas.restore()
        }
    }

    private fun drawScanlines(canvas: Canvas, cBright: Int, cMid: Int) {
        val saveCount = canvas.saveLayer(bitmapRect, null, Canvas.ALL_SAVE_FLAG)
        canvas.clipPath(vignettePath)

        val scanlineCount = 30
        val scanSpeed = when (phase) {
            Phase.THINKING -> 2.8f
            Phase.SPEAKING, Phase.GREETING -> 2.2f
            Phase.LISTENING -> 1.5f
            else -> 0.8f
        }

        for (i in 0 until scanlineCount) {
            val progress = (elapsed * scanSpeed + i * (1f / scanlineCount)) % 1f
            val y = bitmapRect.top + bitmapRect.height() * progress
            val alpha = (40f * (1f - abs(progress - 0.5f) * 2f) * (if (phase == Phase.THINKING) 1.5f else 1f)).toInt().coerceIn(0, 80)
            scanlinePaint.color = Color.argb(alpha, Color.red(cMid), Color.green(cMid), Color.blue(cMid))
            canvas.drawLine(bitmapRect.left, y, bitmapRect.right, y, scanlinePaint)
        }
        canvas.restoreToCount(saveCount)
    }

    private fun drawEyeFlares(canvas: Canvas, cBright: Int, cMid: Int) {
        val eyeY = bitmapRect.top + bitmapRect.height() * eyeCenterYRatio
        val eyeDx = bitmapRect.width() * 0.22f
        val flareR = bitmapRect.width() * 0.08f

        val pulse = when (phase) {
            Phase.LISTENING -> 0.6f + smoothListen * 0.5f
            Phase.THINKING -> 0.5f + 0.3f * sin(elapsed * 2.5f)
            Phase.SPEAKING, Phase.GREETING -> 0.55f + mouthOpen * 0.45f
            else -> 0.35f + 0.1f * sin(elapsed * 1.5f)
        }

        for (dir in floatArrayOf(-1f, 1f)) {
            val ex = bitmapRect.centerX() + dir * eyeDx
            val alpha = (180 * pulse).toInt().coerceIn(0, 255)
            flarePaint.shader = RadialGradient(
                ex, eyeY, flareR,
                intArrayOf(
                    Color.argb(alpha, Color.red(cBright), Color.green(cBright), Color.blue(cBright)),
                    Color.argb((alpha * 0.3f).toInt(), Color.red(cMid), Color.green(cMid), Color.blue(cMid)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(ex, eyeY, flareR, flarePaint)

            val coreR = flareR * 0.35f
            val coreAlpha = (255 * pulse).toInt().coerceIn(0, 255)
            flarePaint.shader = RadialGradient(
                ex, eyeY, coreR,
                intArrayOf(Color.argb(coreAlpha, 200, 255, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(ex, eyeY, coreR, flarePaint)
        }
    }

    private fun drawMouthWave(canvas: Canvas, cBright: Int, cMid: Int) {
        if (mouthOpen < 0.08f) return

        val cx = bitmapRect.centerX()
        val mouthY = bitmapRect.top + bitmapRect.height() * mouthCenterYRatio
        val mouthW = bitmapRect.width() * 0.32f * (0.7f + mouthOpen * 0.5f)
        val waveCount = 6

        for (w in 0 until waveCount) {
            val phaseOffset = w * (2f * PI / waveCount)
            val alpha = (200 * mouthOpen * (0.6f + 0.4f * sin(elapsed * 8f + phaseOffset))).toInt().coerceIn(0, 255)
            val waveH = mouthRect.height() * 0.4f * mouthOpen * (0.7f + 0.3f * sin(elapsed * 12f + phaseOffset)).toFloat()

            mouthWavePaint.color = Color.argb(alpha, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
            mouthWavePaint.strokeWidth = max(1.5f, bitmapRect.width() * 0.006f * (0.8f + 0.4f * sin(elapsed * 6f + w * 0.3f)).toFloat())

            val path = Path()
            path.moveTo(cx - mouthW * 0.5f, mouthY)
            for (xStep in 0..16) {
                val t = xStep / 16f
                val x = cx - mouthW * 0.5f + mouthW * t
                val y = mouthY + sin(t * PI * 2f + elapsed * 14f + phaseOffset).toFloat() * waveH * (1f - abs(t - 0.5f) * 1.5f)
                path.lineTo(x, y)
            }
            canvas.drawPath(path, mouthWavePaint)
        }

        val jawShimmerAlpha = (150 * mouthOpen * (0.5f + 0.5f * sin(elapsed * 10f))).toInt().coerceIn(0, 180)
        val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = max(2f, bitmapRect.width() * 0.008f)
            color = Color.argb(jawShimmerAlpha, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
        val jawPath = Path()
        jawPath.moveTo(cx - mouthW * 0.55f, mouthY + mouthRect.height() * 0.25f)
        jawPath.quadTo(cx, mouthY + mouthRect.height() * 0.55f + sin(elapsed * 8f) * 4f, cx + mouthW * 0.55f, mouthY + mouthRect.height() * 0.25f)
        canvas.drawPath(jawPath, shimmerPaint)
    }

    private fun drawAudioAura(canvas: Canvas, cBright: Int, cMid: Int) {
        if (mouthOpen < 0.05f) return

        val cx = bitmapRect.centerX()
        val mouthY = bitmapRect.top + bitmapRect.height() * mouthCenterYRatio
        val maxR = bitmapRect.width() * 0.35f * (0.5f + mouthOpen * 1.2f)

        for (layer in 0..2) {
            val layerProgress = (elapsed * 1.8f + layer * 0.33f) % 1f
            val r = maxR * layerProgress
            val alpha = (120 * mouthOpen * (1f - layerProgress) * (0.7f + 0.3f * sin(elapsed * 4f))).toInt().coerceIn(0, 150)
            val color = if (layer == 0) cBright else cMid
            auraPaint.shader = RadialGradient(
                cx, mouthY, r,
                intArrayOf(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, mouthY, r, auraPaint)
        }
    }
}