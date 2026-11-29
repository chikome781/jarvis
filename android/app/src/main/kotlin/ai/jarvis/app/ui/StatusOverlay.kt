package ai.jarvis.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import ai.jarvis.app.access.AccessibilityBridge

/**
 * The small floating status pill (v3.0): «🎙 گوش می‌دم…», «در حال فکر…»,
 * «مرحله ۳: زدن «سفارش»» — so the user can watch a hands-free task.
 *
 * Drawn through the accessibility service as TYPE_ACCESSIBILITY_OVERLAY, which
 * needs no extra permission; falls back to a normal app overlay when the
 * "display over other apps" permission was granted, and to nothing (the
 * notification still shows the state) otherwise.
 *
 * It is NOT touchable and NOT focusable: taps and gestures the agent injects
 * pass straight through it, and it never becomes the "active window" that
 * read_screen reads.
 */
object StatusOverlay {

    private val main = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private var wm: WindowManager? = null

    /** v3.1: set by MainActivity — no pill on top of Jarvis's own screen. */
    @Volatile var appVisible: Boolean = false
        set(value) { field = value; update(ai.jarvis.app.conversation.VoiceSession.state.value) }

    /**
     * v3.1: shows the pill only when it helps — a conversation or task is
     * running AND neither the Jarvis app nor the assistant overlay is on screen.
     */
    fun update(s: ai.jarvis.app.conversation.VoiceSession.State) {
        val overlay = ai.jarvis.app.conversation.VoiceSession.overlayVisible.value
        if (!s.phase.active || appVisible || overlay) hide()
        else show(ai.jarvis.app.conversation.VoiceSession.describe(s))
    }

    fun show(text: String) = main.post { showNow(text) }

    fun hide() = main.post { hideNow() }

    private fun showNow(text: String) {
        val existing = view
        if (existing != null) { existing.text = text; return }
        val bridge = AccessibilityBridge.instance
        val ctx: Context
        val type: Int
        if (bridge != null) {
            ctx = bridge
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            val app = ai.jarvis.app.JarvisApp.instance
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(app)) return
            ctx = app
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt() }
        val tv = TextView(ctx).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.62f).toInt()
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            compoundDrawablePadding = dp(6f)
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(124, 160, 255))
                    setSize(dp(7f), dp(7f))
                }, null, null, null,
            )
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(Color.argb(225, 24, 26, 32))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Just below the status bar, so it never covers the clock/icons or
            // an app's title bar for long (a single compact line).
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            val sb = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
            y = (if (sb > 0) ctx.resources.getDimensionPixelSize(sb) else dp(28f)) + dp(4f)
            alpha = 0.95f
        }
        val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        try {
            manager.addView(tv, lp)
            view = tv
            wm = manager
        } catch (_: Exception) {
            // No overlay permission / service gone: the notification is enough.
        }
    }

    private fun hideNow() {
        val v = view ?: return
        runCatching { wm?.removeView(v) }
        view = null
        wm = null
    }
}
