package ai.jarvis.core.holo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Vec3Test {

    private fun assertClose(expected: Float, actual: Float, eps: Float = 1e-4f) {
        assertTrue(abs(expected - actual) < eps, "expected $expected, got $actual")
    }

    @Test
    fun `plus minus times`() {
        val a = Vec3(1f, 2f, 3f)
        val b = Vec3(4f, 5f, 6f)
        assertEquals(Vec3(5f, 7f, 9f), a + b)
        assertEquals(Vec3(-3f, -3f, -3f), a - b)
        assertEquals(Vec3(2f, 4f, 6f), a * 2f)
    }

    @Test
    fun `length and normalized`() {
        val v = Vec3(3f, 4f, 0f)
        assertClose(5f, v.length())
        val n = v.normalized()
        assertClose(1f, n.length())
    }

    @Test
    fun `normalized of zero vector does not divide by zero`() {
        assertEquals(Vec3.ZERO, Vec3.ZERO.normalized())
    }

    @Test
    fun `cross product of x and y axes is z axis`() {
        val x = Vec3(1f, 0f, 0f)
        val y = Vec3(0f, 1f, 0f)
        val z = x.cross(y)
        assertClose(0f, z.x)
        assertClose(0f, z.y)
        assertClose(1f, z.z)
    }

    @Test
    fun `dot product of perpendicular vectors is zero`() {
        val x = Vec3(1f, 0f, 0f)
        val y = Vec3(0f, 1f, 0f)
        assertClose(0f, x.dot(y))
    }

    @Test
    fun `rotateY by 90 degrees maps +z to +x`() {
        val v = Vec3(0f, 0f, 1f)
        val r = v.rotateY((PI / 2).toFloat())
        assertClose(1f, r.x)
        assertClose(0f, r.y)
        assertClose(0f, r.z, 1e-3f)
    }

    @Test
    fun `rotateX by 90 degrees maps +y to +z`() {
        val v = Vec3(0f, 1f, 0f)
        val r = v.rotateX((PI / 2).toFloat())
        assertClose(0f, r.x)
        assertClose(0f, r.y, 1e-3f)
        assertClose(1f, r.z)
    }

    @Test
    fun `rotateZ by 90 degrees maps +x to +y`() {
        val v = Vec3(1f, 0f, 0f)
        val r = v.rotateZ((PI / 2).toFloat())
        assertClose(0f, r.x, 1e-3f)
        assertClose(1f, r.y)
        assertClose(0f, r.z)
    }

    @Test
    fun `rotation preserves length`() {
        val v = Vec3(1f, 2f, 3f)
        val r = v.rotateX(0.7f).rotateY(1.1f).rotateZ(0.4f)
        assertClose(v.length(), r.length(), 1e-3f)
    }
}
