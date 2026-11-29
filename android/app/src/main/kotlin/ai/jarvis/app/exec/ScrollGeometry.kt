package ai.jarvis.app.exec

/**
 * v3.2: pure scroll math, kept free of Android types so it is unit tested on
 * the JVM (ScrollGeometryTest).
 *
 * Why it exists: v3.1 scrolled the FIRST scrollable node depth-first. On
 * Samsung One UI Settings that is often the collapsing app bar or a small
 * container, not the main list, so the screen barely moved while every
 * scroll reported success.
 */
object ScrollGeometry {

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        fun clippedTo(w: Int, h: Int): Box =
            Box(left.coerceIn(0, w), top.coerceIn(0, h), right.coerceIn(0, w), bottom.coerceIn(0, h))
        fun area(): Long = if (width <= 0 || height <= 0) 0L else width.toLong() * height.toLong()
    }

    /** Orientation of a scrollable, as far as the node tells us. */
    enum class Axis { VERTICAL, HORIZONTAL, UNKNOWN }

    data class Candidate(val box: Box, val axis: Axis)

    /**
     * Picks the scrollable to act on: the one with the LARGEST visible area on
     * screen. For up/down, horizontal-only scrollers (carousels, tab strips)
     * are skipped and known-vertical lists win over unknown ones of similar
     * size. Returns the index into [candidates], or null when none fits.
     */
    fun pick(candidates: List<Candidate>, direction: String, screenW: Int, screenH: Int): Int? {
        val vertical = direction == "up" || direction == "down"
        val scored = candidates.mapIndexedNotNull { i, c ->
            val area = c.box.clippedTo(screenW, screenH).area()
            if (area <= 0L) return@mapIndexedNotNull null
            val fits = when {
                vertical -> c.axis != Axis.HORIZONTAL
                else -> c.axis != Axis.VERTICAL
            }
            if (!fits) return@mapIndexedNotNull null
            val preferred = if (vertical) c.axis == Axis.VERTICAL else c.axis == Axis.HORIZONTAL
            // A known-orientation list gets a 25% bonus so a same-size unknown
            // wrapper (e.g. a FrameLayout marked scrollable) does not beat it.
            val score = if (preferred) area + area / 4 else area
            i to score
        }
        return scored.maxByOrNull { it.second }?.first
    }

    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int)

    /**
     * The swipe that scrolls [direction] ("down" = reveal content below, i.e.
     * finger moves up). It starts inside [area] (the list) when known, so
     * nested scrolling (CoordinatorLayout on One UI) routes it to the list;
     * otherwise the whole screen. It stays clear of the status bar and the
     * gesture-navigation strip at the bottom.
     */
    fun swipeFor(direction: String, amount: String, area: Box?, screenW: Int, screenH: Int): Swipe {
        val safeTop = (screenH * 0.08f).toInt()
        val safeBottom = (screenH * 0.90f).toInt()
        val raw = area?.clippedTo(screenW, screenH)?.takeIf { it.width > 40 && it.height > 80 }
        val b = raw?.let { Box(it.left, maxOf(it.top, safeTop), it.right, minOf(it.bottom, safeBottom)) }
            ?.takeIf { it.height > 80 }
            ?: Box(0, safeTop, screenW, safeBottom)
        val fraction = when (amount) {
            "small" -> 0.30f
            "large" -> 0.80f
            else -> 0.60f
        }
        val cx = b.centerX
        val cy = b.centerY
        val dy = (b.height * fraction).toInt().coerceAtLeast(60)
        val dx = (b.width * fraction).toInt().coerceAtLeast(60)
        return when (direction) {
            "down" -> Swipe(cx, cy + dy / 2, cx, cy - dy / 2)
            "up" -> Swipe(cx, cy - dy / 2, cx, cy + dy / 2)
            "left" -> Swipe(cx + dx / 2, cy, cx - dx / 2, cy)
            else -> Swipe(cx - dx / 2, cy, cx + dx / 2, cy)
        }
    }
}
