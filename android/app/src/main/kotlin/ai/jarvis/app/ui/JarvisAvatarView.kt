package ai.jarvis.app.ui

import ai.jarvis.app.R
import ai.jarvis.app.conversation.VoiceSession.Phase
import ai.jarvis.core.holo.FaceMesh
import ai.jarvis.core.holo.HoloAnimator
import ai.jarvis.core.holo.HoloHeadMesh
import ai.jarvis.core.holo.HoloMood
import ai.jarvis.core.holo.Projector
import ai.jarvis.core.holo.Vec3
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Real-time 3D holographic AI head.
 *
 * Renders the 468-point MediaPipe `canonical_face_model.obj` (plus a
 * procedural cranium/neck from [HoloHeadMesh]) with a software perspective
 * projection and back-to-front depth sorting ([Projector], pure Kotlin and
 * unit tested in `:core`). No bitmap, no frame, no vignette circle: the
 * glowing cyan wireframe + triangle fill materializes directly out of
 * `#000000` so it floats convincingly over any background (main screen,
 * side-key sheet, or the transparent [StatusOverlay] above other apps).
 *
 * Animation (breathing head motion, blinking, jaw/lip movement driven by
 * [updateState]'s speech level) is computed by [HoloAnimator], also pure
 * Kotlin and unit tested — this view only turns that into pixels.
 */
class JarvisAvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var phase: Phase = Phase.OFF
    private var targetListen: Float = 0f
    private var targetSpeech: Float = 0f
    private var smoothListen: Float = 0f

    private var lastFrameMs: Long = 0L
    private var elapsed: Float = 0f
    private var attached: Boolean = false
    private var appearProgress: Float = 0f // 0..1 sweep-in on first attach

    private val animator = HoloAnimator()
    private var mesh: FaceMesh? = null

    // Reused scratch buffers (no per-frame allocation in onDraw).
    private var transformed: Array<Vec3> = emptyArray()
    private var projX: FloatArray = FloatArray(0)
    private var projY: FloatArray = FloatArray(0)
    private var projDepth: FloatArray = FloatArray(0)
    private var triOrder: IntArray = IntArray(0)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }
    private val wirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }
    private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }
    private val scanBeamPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val trianglePath = Path()

    init {
        loadMesh()
    }

    private fun loadMesh() {
        mesh = runCatching {
            val obj = resources.assets.open("canonical_face_model.obj").use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            val face = FaceMesh.parse(obj)
            HoloHeadMesh.build(face)
        }.onFailure { e ->
            Log.e(TAG, "failed to load canonical_face_model.obj, hologram will not render", e)
        }.getOrNull()
        mesh?.let { m ->
            transformed = Array(m.vertices.size) { Vec3.ZERO }
            projX = FloatArray(m.vertices.size)
            projY = FloatArray(m.vertices.size)
            projDepth = FloatArray(m.vertices.size)
            triOrder = IntArray(m.triangles.size) { it }
        }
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
        appearProgress = 0f
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        attached = false
        super.onDetachedFromWindow()
    }

    private fun moodFor(phase: Phase): HoloMood = when (phase) {
        Phase.LISTENING -> HoloMood.LISTENING
        Phase.THINKING -> HoloMood.THINKING
        Phase.ACTING -> HoloMood.ACTING
        Phase.SPEAKING, Phase.GREETING -> HoloMood.SPEAKING
        else -> HoloMood.IDLE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val m = mesh
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(Color.BLACK)
        if (m == null || w <= 2f || h <= 2f) return

        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs) / 1000f).coerceIn(0.004f, 0.05f)
        lastFrameMs = now
        elapsed += dt
        appearProgress = min(1f, appearProgress + dt / APPEAR_DURATION_S)

        smoothListen += (targetListen - smoothListen) * (1f - kotlin.math.exp((-18f * dt).toDouble()).toFloat())
        val pose = animator.advance(dt, moodFor(phase), targetSpeech)

        val (cBright, cMid, cDeep) = colorsFor(phase)

        val cx = w * 0.5f
        val cy = h * 0.46f
        val scale = min(w, h) * 0.072f
        val focal = 26f

        // ---- Transform every vertex: head pose rotation, then eye/mouth morph ----
        val yaw = pose.yawRad + 0.22f * sin(elapsed * 0.35f) * 0f // reserved for future head-tracking input
        val pitch = pose.pitchRad
        val roll = pose.rollRad
        val eyeOpen = pose.eyeOpen
        val mouthOpen = pose.mouthOpen

        for (i in m.vertices.indices) {
            var v = m.vertices[i]
            v = morphEyelids(m, i, v, eyeOpen)
            v = morphJaw(m, i, v, mouthOpen)
            v = v.rotateY(yaw).rotateX(pitch).rotateZ(roll)
            transformed[i] = v
        }

        // ---- Project ----
        for (i in transformed.indices) {
            val p = Projector.project(transformed[i], cx, cy, scale, focal)
            projX[i] = p.x
            projY[i] = p.y
            projDepth[i] = p.depth
        }

        // ---- Depth sort + draw triangles back-to-front ----
        val order = Projector.depthSortedTriangles(m, transformed.asList())
        val appearY = h * (1f - easeOutCubic(appearProgress)) // bottom-to-top materialize sweep
        drawTriangles(canvas, m, order, cBright, cMid, cDeep, appearY, h)

        drawScanlines(canvas, cMid, cx, cy, scale)
        drawEyeGlow(canvas, m, cBright, pose.eyeOpen)
        if (appearProgress < 1f) drawAppearBeam(canvas, w, h, appearProgress, cBright)

        if (attached) postInvalidateOnAnimation()
    }

    /** Pulls eyelid landmark vertices together vertically as eyeOpen -> 0 (a blink). */
    private fun morphEyelids(mesh: FaceMesh, index: Int, v: Vec3, eyeOpen: Float): Vec3 {
        if (eyeOpen >= 0.999f) return v
        val close = 1f - eyeOpen
        val isRightUpper = index in FaceMesh.Landmarks.RIGHT_EYE_UPPER
        val isRightLower = index in FaceMesh.Landmarks.RIGHT_EYE_LOWER
        val isLeftUpper = index in FaceMesh.Landmarks.LEFT_EYE_UPPER
        val isLeftLower = index in FaceMesh.Landmarks.LEFT_EYE_LOWER
        if (!isRightUpper && !isRightLower && !isLeftUpper && !isLeftLower) return v
        val midY = if (isRightUpper || isRightLower) {
            eyeMidY(mesh, FaceMesh.Landmarks.RIGHT_EYE_ALL)
        } else {
            eyeMidY(mesh, FaceMesh.Landmarks.LEFT_EYE_ALL)
        }
        val newY = v.y + (midY - v.y) * close
        return Vec3(v.x, newY, v.z)
    }

    private val eyeMidCache = HashMap<List<Int>, Float>()
    private fun eyeMidY(mesh: FaceMesh, indices: List<Int>): Float =
        eyeMidCache.getOrPut(indices) { mesh.centroid(indices).y }

    /** Opens the jaw/lower-lip vertices downward and inner lips apart as mouthOpen -> 1. */
    private fun morphJaw(mesh: FaceMesh, index: Int, v: Vec3, mouthOpen: Float): Vec3 {
        if (mouthOpen <= 0.001f) return v
        val drop = mouthOpen * JAW_DROP_UNITS
        val isLowerLip = index in FaceMesh.Landmarks.LOWER_LIP_OUTER || index in FaceMesh.Landmarks.LOWER_LIP_INNER
        val isJaw = index in FaceMesh.Landmarks.JAW_LINE
        val isChin = index == FaceMesh.Landmarks.CHIN_TIP
        return when {
            isLowerLip -> Vec3(v.x, v.y - drop, v.z)
            isChin -> Vec3(v.x, v.y - drop * 0.8f, v.z)
            isJaw -> Vec3(v.x, v.y - drop * 0.35f, v.z)
            else -> v
        }
    }

    private fun colorsFor(phase: Phase): Triple<Int, Int, Int> = when (phase) {
        Phase.LISTENING -> Triple(Color.rgb(80, 255, 255), Color.rgb(30, 200, 230), Color.rgb(5, 40, 70))
        Phase.THINKING -> Triple(Color.rgb(180, 160, 255), Color.rgb(100, 160, 255), Color.rgb(20, 20, 60))
        Phase.ACTING -> Triple(Color.rgb(255, 200, 90), Color.rgb(90, 160, 255), Color.rgb(35, 25, 18))
        Phase.SPEAKING, Phase.GREETING -> Triple(Color.rgb(100, 255, 255), Color.rgb(50, 190, 250), Color.rgb(8, 38, 75))
        else -> Triple(Color.rgb(60, 220, 250), Color.rgb(40, 120, 210), Color.rgb(6, 22, 48))
    }

    private fun drawTriangles(
        canvas: Canvas,
        mesh: FaceMesh,
        order: List<Int>,
        cBright: Int,
        cMid: Int,
        cDeep: Int,
        appearCutoffY: Float,
        viewH: Float,
    ) {
        val flicker = 0.92f + 0.08f * sin(elapsed * 23f)
        for (triIndex in order) {
            val (a, b, c) = mesh.triangles[triIndex]
            val ay = projY[a]; val by = projY[b]; val cy = projY[c]
            // Materialization sweep: only draw triangles already "scanned" (bottom-up reveal).
            if (min(ay, min(by, cy)) > appearCutoffY + viewH * 0.06f) continue

            val facing = Projector.facingCamera(transformed[a], transformed[b], transformed[c])
            val lit = ((facing + 1f) * 0.5f).coerceIn(0f, 1f) // 0 = away from camera, 1 = toward camera
            if (lit < 0.08f) continue // back-face cull (cheap, avoids drawing the inside of the dome)

            val depthNorm = ((projDepth[a] + projDepth[b] + projDepth[c]) / 3f + 10f) / 20f
            val rim = (1f - lit).coerceIn(0f, 1f) // Fresnel-ish: silhouette edges glow brighter
            val baseAlpha = (40 + 90 * lit + 70 * rim).toInt().coerceIn(0, 170)
            val alpha = (baseAlpha * flicker).toInt().coerceIn(0, 190)
            val color = if (lit > 0.6f) cBright else if (lit > 0.3f) cMid else cDeep

            trianglePath.reset()
            trianglePath.moveTo(projX[a], projY[a])
            trianglePath.lineTo(projX[b], projY[b])
            trianglePath.lineTo(projX[c], projY[c])
            trianglePath.close()

            fillPaint.color = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawPath(trianglePath, fillPaint)

            if (lit > 0.25f) {
                val wireAlpha = (60 + 100 * rim).toInt().coerceIn(0, 160)
                wirePaint.color = Color.argb(wireAlpha, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
                canvas.drawPath(trianglePath, wirePaint)
            }
        }
        // A sparse scattering of bright vertex "nodes" along the silhouette for the sci-fi look.
        nodePaint.color = Color.argb(200, Color.red(cBright), Color.green(cBright), Color.blue(cBright))
        var nodeCount = 0
        for (i in mesh.vertices.indices step 7) {
            if (projY[i] > appearCutoffY + viewH * 0.06f) continue
            canvas.drawCircle(projX[i], projY[i], 1.6f, nodePaint)
            nodeCount++
            if (nodeCount > 140) break // cheap cap; purely decorative
        }
    }

    private fun drawScanlines(canvas: Canvas, cMid: Int, cx: Float, cy: Float, scale: Float) {
        val top = cy - scale * 12f
        val bottom = cy + scale * 14f
        val left = cx - scale * 9f
        val right = cx + scale * 9f
        val speed = when (phase) {
            Phase.THINKING -> 2.8f
            Phase.SPEAKING, Phase.GREETING -> 2.2f
            Phase.LISTENING -> 1.5f
            else -> 0.8f
        }
        val lineCount = 18
        for (i in 0 until lineCount) {
            val progress = (elapsed * speed + i * (1f / lineCount)) % 1f
            val y = top + (bottom - top) * progress
            val alpha = (36f * (1f - abs(progress - 0.5f) * 2f)).toInt().coerceIn(0, 70)
            scanPaint.color = Color.argb(alpha, Color.red(cMid), Color.green(cMid), Color.blue(cMid))
            canvas.drawLine(left, y, right, y, scanPaint)
        }
    }

    private fun drawEyeGlow(canvas: Canvas, mesh: FaceMesh, cBright: Int, eyeOpen: Float) {
        if (eyeOpen < 0.15f) return
        val pulse = when (phase) {
            Phase.LISTENING -> 0.6f + smoothListen * 0.5f
            Phase.THINKING -> 0.5f + 0.3f * sin(elapsed * 2.5f)
            else -> 0.5f
        }
        for (indices in listOf(FaceMesh.Landmarks.RIGHT_EYE_ALL, FaceMesh.Landmarks.LEFT_EYE_ALL)) {
            var sx = 0f; var sy = 0f
            for (i in indices) { sx += projX[i]; sy += projY[i] }
            val ex = sx / indices.size
            val ey = sy / indices.size
            val r = 10f * eyeOpen
            val alpha = (220 * pulse * eyeOpen).toInt().coerceIn(0, 255)
            flarePaint.shader = RadialGradient(
                ex, ey, r,
                intArrayOf(Color.argb(alpha, 210, 255, 255), Color.argb((alpha * 0.25f).toInt(), Color.red(cBright), Color.green(cBright), Color.blue(cBright)), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(ex, ey, r, flarePaint)
        }
    }

    /** Bottom-to-top projector scan-beam sweep played once on materialization. */
    private fun drawAppearBeam(canvas: Canvas, w: Float, h: Float, progress: Float, cBright: Int) {
        val y = h * (1f - easeOutCubic(progress))
        val beamH = h * 0.12f
        val alpha = (160 * (1f - progress)).toInt().coerceIn(0, 200)
        scanBeamPaint.shader = LinearGradientVertical(y - beamH, y + beamH, cBright, alpha)
        canvas.drawRect(0f, y - beamH, w, y + beamH, scanBeamPaint)
    }

    private fun LinearGradientVertical(top: Float, bottom: Float, color: Int, alpha: Int): Shader =
        android.graphics.LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(Color.TRANSPARENT, Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )

    private fun easeOutCubic(t: Float): Float {
        val c = (t - 1f)
        return 1f + c * c * c
    }

    companion object {
        private const val TAG = "JarvisAvatarView"
        private const val APPEAR_DURATION_S = 0.55f
        private const val JAW_DROP_UNITS = 1.6f
    }
}
