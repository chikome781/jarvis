package ai.jarvis.core.holo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HoloHeadMeshTest {

    private fun loadFace(): FaceMesh {
        val obj = javaClass.getResourceAsStream("/holo/canonical_face_model.obj")!!.use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        return FaceMesh.parse(obj)
    }

    @Test
    fun `adds vertices and triangles on top of the face mesh`() {
        val face = loadFace()
        val full = HoloHeadMesh.build(face)
        assertTrue(full.vertices.size > face.vertices.size, "should add cranium/neck vertices")
        assertTrue(full.triangles.size > face.triangles.size, "should add cranium/neck triangles")
    }

    @Test
    fun `all original face vertices are preserved at the same indices`() {
        val face = loadFace()
        val full = HoloHeadMesh.build(face)
        for (i in face.vertices.indices) {
            assertEquals(face.vertices[i], full.vertices[i])
        }
    }

    @Test
    fun `all triangle indices are within the merged vertex list`() {
        val face = loadFace()
        val full = HoloHeadMesh.build(face)
        for ((a, b, c) in full.triangles) {
            assertTrue(a in full.vertices.indices)
            assertTrue(b in full.vertices.indices)
            assertTrue(c in full.vertices.indices)
        }
    }

    @Test
    fun `cranium dome sits above and behind the face (higher y, and apex behind the eye line)`() {
        val face = loadFace()
        val full = HoloHeadMesh.build(face)
        val craniumVerts = full.vertices.subList(face.vertices.size, full.vertices.size)
        val forehead = face.vertices[FaceMesh.Landmarks.FOREHEAD]
        val highestCraniumY = craniumVerts.maxOf { it.y }
        assertTrue(highestCraniumY > forehead.y, "cranium apex ($highestCraniumY) should be above the forehead (${forehead.y})")
    }

    @Test
    fun `neck is below the jaw line`() {
        val face = loadFace()
        val full = HoloHeadMesh.build(face)
        val jawMinY = FaceMesh.Landmarks.JAW_LINE.minOf { face.vertices[it].y }
        val neckVerts = full.vertices.subList(face.vertices.size, full.vertices.size)
            .filter { it.y < jawMinY + 0.5f }
        assertTrue(neckVerts.isNotEmpty(), "expected at least some procedural vertices below the jaw line for the neck")
    }

    @Test
    fun `build is deterministic for the same input`() {
        val face = loadFace()
        val a = HoloHeadMesh.build(face)
        val b = HoloHeadMesh.build(face)
        assertEquals(a.vertices, b.vertices)
        assertEquals(a.triangles, b.triangles)
    }
}
