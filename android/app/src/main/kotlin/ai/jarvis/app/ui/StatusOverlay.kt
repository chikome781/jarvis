package ai.jarvis.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import ai.jarvis.app.access.AccessibilityBridge
import ai.jarvis.app.conversation.VoiceSession
import ai.jarvis.app.voice.AudioCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

// The views below are only ever built from the Accessibility service or the
// Application context (never an Activity), both of which live as long as the
// process does, so holding them here does not leak anything shorter-lived.
@SuppressLint("StaticFieldLeak")
object StatusOverlay {

    private val main = Handler(Looper.getMainLooper())
    private var container: FrameLayout? = null
    private var avatar: JarvisAvatarView? = null
    private var label: TextView? = null
    private var wm: WindowManager? = null
    private var scope: CoroutineScope? = null

    @Volatile var appVisible: Boolean = false
        set(value) { field = value; update(VoiceSession.state.value) }

    fun update(s: VoiceSession.State) {
        val overlay = VoiceSession.overlayVisible.value
        if (!s.phase.active || appVisible || overlay) hide()
        else show(VoiceSession.describe(s), s.phase)
    }

    fun show(text: String, phase: VoiceSession.Phase = VoiceSession.Phase.OFF) = main.post { showNow(text, phase) }

    fun hide() = main.post { hideNow() }

    private fun accentFor(phase: VoiceSession.Phase): Int = when (phase) {
        VoiceSession.Phase.LISTENING -> Color.rgb(56, 242, 255)
        VoiceSession.Phase.THINKING -> Color.rgb(158, 134, 255)
        VoiceSession.Phase.ACTING -> Color.rgb(245, 183, 79)
        else -> Color.rgb(79, 156, 255)
    }

    private fun showNow(text: String, phase: VoiceSession.Phase) {
        val accent = accentFor(phase)
        if (container != null) {
            label?.text = text
            return
        }
        val bridge = AccessibilityBridge.instance
        val ctx: Context
        val type: Int
        if (bridge != null) {
            ctx = bridge
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            val app = ai.jarvis.app.JarvisApp.instance
            if (!Settings.canDrawOverlays(app)) return
            ctx = app
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt() }
        val cardW = dp(96f)
        val cardH = dp(96f)

        val av = JarvisAvatarView(ctx).apply {
            updateState(phase, AudioCapture.level.value, VoiceSession.speechLevel.value)
        }

        val tv = TextView(ctx).apply {
            this.text = text
            setTextColor(Color.rgb(228, 240, 252))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4f), dp(2f), dp(4f), dp(2f))
            setBackgroundColor(Color.argb(160, 3, 6, 12))
        }

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            elevation = dp(8f).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(av, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(
                tv,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
            )
        }

        val lp = WindowManager.LayoutParams(
            cardW,
            cardH,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(8f)
            // A fixed 24dp approximates the status bar height closely enough for
            // a small corner badge; reading the real value needs either the
            // internal "status_bar_height" resource (unsupported, DiscouragedApi)
            // or a window-attached inset callback, which is overkill here.
            y = dp(24f) + dp(6f)
        }

        val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        try {
            manager.addView(root, lp)
            container = root
            avatar = av
            label = tv
            wm = manager
            scope?.cancel()
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { s ->
                s.launch {
                    combine(VoiceSession.state, AudioCapture.level, VoiceSession.speechLevel) { st, listen, speech ->
                        Triple(st, listen, speech)
                    }.collect { (st, listen, speech) ->
                        avatar?.updateState(st.phase, listen, speech)
                        label?.text = VoiceSession.describe(st)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun hideNow() {
        scope?.cancel()
        scope = null
        val v = container ?: return
        runCatching { wm?.removeView(v) }
        container = null
        avatar = null
        label = null
        wm = null
    }
}