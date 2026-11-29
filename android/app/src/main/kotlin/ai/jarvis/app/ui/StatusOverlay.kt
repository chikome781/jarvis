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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.8f).toInt()
            setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(Color.argb(205, 20, 24, 38))
                setStroke(dp(1f), Color.argb(200, 90, 200, 255))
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
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(34f)
            alpha = 0.92f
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
