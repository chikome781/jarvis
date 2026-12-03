package ai.jarvis.core.holo

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FaceMeshTest {

    private fun loadObj(): String =
        javaClass.getResourceAsStream("/holo/canonical_face_model.obj")!!.use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    @Test
    fun `parses the canonical 468-vertex mesh`() {
        val mesh = FaceMesh.parse(loadObj())
        assertEquals(468, mesh.vertices.size)
        assertEquals(898, mesh.triangles.size)
    }

    @Test
    fun `all triangle indices are in range`() {
        val mesh = FaceMesh.parse(loadObj())
        for ((a, b, c) in mesh.triangles) {
            assertTrue(a in mesh.vertices.indices, "index $a out of range")
            assertTrue(b in mesh.vertices.indices, "index $b out of range")
            assertTrue(c in mesh.vertices.indices, "index $c out of range")
        }
    }

    @Test
    fun `eyelid landmarks are vertically ordered (upper above lower)`() {
        val mesh = FaceMesh.parse(loadObj())
        val rightUpperY = mesh.centroid(FaceMesh.Landmarks.RIGHT_EYE_UPPER).y
        val rightLowerY = mesh.centroid(FaceMesh.Landmarks.RIGHT_EYE_LOWER).y
        val leftUpperY = mesh.centroid(FaceMesh.Landmarks.LEFT_EYE_UPPER).y
        val leftLowerY = mesh.centroid(FaceMesh.Landmarks.LEFT_EYE_LOWER).y
        assertTrue(rightUpperY > rightLowerY, "right eyelid: upper ($rightUpperY) should be above lower ($rightLowerY)")
        assertTrue(leftUpperY > leftLowerY, "left eyelid: upper ($leftUpperY) should be above lower ($leftLowerY)")
    }

    @Test
    fun `left and right eyes are mirrored across the x axis`() {
        val mesh = FaceMesh.parse(loadObj())
        val right = mesh.centroid(FaceMesh.Landmarks.RIGHT_EYE_ALL)
        val left = mesh.centroid(FaceMesh.Landmarks.LEFT_EYE_ALL)
        assertTrue(right.x < 0f, "right eye should be at negative x, got ${right.x}")
        assertTrue(left.x > 0f, "left eye should be at positive x, got ${left.x}")
        assertTrue(abs(right.x + left.x) < 0.5f, "eyes should be roughly mirrored: ${right.x} vs ${left.x}")
        assertTrue(abs(right.y - left.y) < 0.5f, "eyes should be at roughly the same height")
    }

    @Test
    fun `lip landmarks are vertically ordered (upper above lower)`() {
        val mesh = FaceMesh.parse(loadObj())
        val upperY = mesh.centroid(FaceMesh.Landmarks.UPPER_LIP_OUTER).y
        val lowerY = mesh.centroid(FaceMesh.Landmarks.LOWER_LIP_OUTER).y
        assertTrue(upperY > lowerY, "upper lip ($upperY) should be above lower lip ($lowerY)")
    }

    @Test
    fun `chin is the lowest point of the jaw line`() {
        val mesh = FaceMesh.parse(loadObj())
        val chinY = mesh.vertices[FaceMesh.Landmarks.CHIN_TIP].y
        val jawMinY = FaceMesh.Landmarks.JAW_LINE.minOf { mesh.vertices[it].y }
        assertTrue(chinY <= jawMinY + 0.01f, "chin ($chinY) should be at or below the rest of the jaw line ($jawMinY)")
    }

    @Test
    fun `forehead is above the nose tip which is above the chin`() {
        val mesh = FaceMesh.parse(loadObj())
        val forehead = mesh.vertices[FaceMesh.Landmarks.FOREHEAD].y
        val nose = mesh.vertices[FaceMesh.Landmarks.NOSE_TIP].y
        val chin = mesh.vertices[FaceMesh.Landmarks.CHIN_TIP].y
        assertTrue(forehead > nose, "forehead ($forehead) should be above the nose ($nose)")
        assertTrue(nose > chin, "nose ($nose) should be above the chin ($chin)")
    }

    @Test
    fun `parses faces with vertex-texture-normal slashes and negative indices`() {
        val obj = """
            v 0 0 0
            v 1 0 0
            v 0 1 0
            v 0 0 1
            f 1/1/1 2/2/2 3/3/3
            f -1 -2 -3
        """.trimIndent()
        val mesh = FaceMesh.parse(obj)
        assertEquals(4, mesh.vertices.size)
        assertEquals(2, mesh.triangles.size)
        assertEquals(Triple(0, 1, 2), mesh.triangles[0])
        // -1 -2 -3 relative to 4 vertices => indices 3, 2, 1
        assertEquals(Triple(3, 2, 1), mesh.triangles[1])
    }

    @Test
    fun `fan-triangulates polygons with more than 3 vertices`() {
        val obj = """
            v 0 0 0
            v 1 0 0
            v 1 1 0
            v 0 1 0
            f 1 2 3 4
        """.trimIndent()
        val mesh = FaceMesh.parse(obj)
        assertEquals(2, mesh.triangles.size)
        assertEquals(Triple(0, 1, 2), mesh.triangles[0])
        assertEquals(Triple(0, 2, 3), mesh.triangles[1])
    }
}
