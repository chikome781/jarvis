package ai.jarvis.app

import ai.jarvis.app.exec.ScrollGeometry
import ai.jarvis.app.exec.ScrollGeometry.Axis
import ai.jarvis.app.exec.ScrollGeometry.Box
import ai.jarvis.app.exec.ScrollGeometry.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.2: picking the scrollable on One UI-like layouts, and where the fallback swipe goes. */
class ScrollGeometryTest {
    private val w = 1080
    private val h = 2340

    @Test
    fun `largest list wins over the collapsing app bar that comes first`() {
        val cands = listOf(
            Candidate(Box(0, 0, 1080, 520), Axis.UNKNOWN),        // collapsing app bar / small container
            Candidate(Box(0, 520, 1080, 2200), Axis.VERTICAL),     // main settings list
        )
        assertEquals(1, ScrollGeometry.pick(cands, "down", w, h))
        assertEquals(1, ScrollGeometry.pick(cands, "up", w, h))
    }

    @Test
    fun `horizontal carousels are skipped for up and down`() {
        val cands = listOf(
            Candidate(Box(0, 300, 1080, 2000), Axis.HORIZONTAL),
            Candidate(Box(0, 600, 1080, 1500), Axis.UNKNOWN),
        )
        assertEquals(1, ScrollGeometry.pick(cands, "down", w, h))
        assertEquals(0, ScrollGeometry.pick(cands, "left", w, h))
        assertNull(ScrollGeometry.pick(listOf(cands[0]), "down", w, h))
    }

    @Test
    fun `a known vertical list beats a slightly bigger unknown wrapper`() {
        val cands = listOf(
            Candidate(Box(0, 200, 1080, 2200), Axis.UNKNOWN),
            Candidate(Box(0, 400, 1080, 2200), Axis.VERTICAL),
        )
        assertEquals(1, ScrollGeometry.pick(cands, "down", w, h))
    }

    @Test
    fun `off-screen area does not count`() {
        val cands = listOf(
            Candidate(Box(0, 2000, 1080, 9000), Axis.VERTICAL),   // mostly below the screen
            Candidate(Box(0, 300, 1080, 1900), Axis.VERTICAL),
        )
        assertEquals(1, ScrollGeometry.pick(cands, "down", w, h))
        assertNull(ScrollGeometry.pick(emptyList(), "down", w, h))
    }

    @Test
    fun `swipe for down starts inside the list and moves the finger up`() {
        val list = Box(0, 520, 1080, 2200)
        val s = ScrollGeometry.swipeFor("down", "screen", list, w, h)
        assertEquals(540, s.x1)
        assertTrue(s.y1 > s.y2)
        assertTrue(s.y1 in 520..2200 && s.y2 in 520..2200)
        assertTrue("stays above the gesture bar", s.y1 < (h * 0.90).toInt() + 1)
    }

    @Test
    fun `swipe for up moves the finger down, and falls back to the screen with no list`() {
        val s = ScrollGeometry.swipeFor("up", "large", null, w, h)
        assertTrue(s.y2 > s.y1)
        assertTrue(s.y1 >= (h * 0.08).toInt())
        assertTrue(s.y2 <= (h * 0.90).toInt())
        val l = ScrollGeometry.swipeFor("left", "screen", null, w, h)
        assertTrue(l.x1 > l.x2)
    }
}
