package ai.jarvis.core.holo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProjectorTest {

    @Test
    fun `a point at the center with no offset projects to the viewport center`() {
        val p = Projector.project(Vec3(0f, 0f, 0f), cx = 100f, cy = 100f, scale = 50f, focalLength = 10f)
        assertEquals(100f, p.x, 0.01f)
        assertEquals(100f, p.y, 0.01f)
    }

    @Test
    fun `positive x moves right, positive y moves up on screen (screen y is flipped)`() {
        val right = Projector.project(Vec3(1f, 0f, 0f), 100f, 100f, 50f, 10f)
        val up = Projector.project(Vec3(0f, 1f, 0f), 100f, 100f, 50f, 10f)
        assertTrue(right.x > 100f, "positive x should move right on screen")
        assertTrue(up.y < 100f, "positive y should move up on screen (lower pixel y)")
    }

    @Test
    fun `points closer to the camera (more negative z) project larger (more off-center)`() {
        val far = Projector.project(Vec3(1f, 0f, 2f), 100f, 100f, 50f, 10f)
        val near = Projector.project(Vec3(1f, 0f, -2f), 100f, 100f, 50f, 10f)
        val farOffset = far.x - 100f
        val nearOffset = near.x - 100f
        assertTrue(nearOffset > farOffset, "points nearer the camera should appear more offset (perspective)")
    }

    @Test
    fun `depth sorts triangles back-to-front`() {
        val mesh = FaceMesh(
            vertices = listOf(
                Vec3(0f, 0f, 5f), Vec3(1f, 0f, 5f), Vec3(0f, 1f, 5f), // far triangle, idx 0,1,2
                Vec3(0f, 0f, -5f), Vec3(1f, 0f, -5f), Vec3(0f, 1f, -5f), // near triangle, idx 3,4,5
            ),
            triangles = listOf(
                Triple(0, 1, 2), // far (z=5)
                Triple(3, 4, 5), // near (z=-5)
            ),
        )
        val order = Projector.depthSortedTriangles(mesh, mesh.vertices)
        assertEquals(listOf(0, 1), order, "farthest triangle (index 0, z=5) should be drawn first")
    }

    @Test
    fun `facingCamera returns positive for a triangle whose normal points toward +z`() {
        // Triangle in the XY plane, vertices wound so the normal points +z.
        val a = Vec3(0f, 0f, 0f)
        val b = Vec3(1f, 0f, 0f)
        val c = Vec3(0f, 1f, 0f)
        val facing = Projector.facingCamera(a, b, c)
        assertTrue(facing > 0f, "expected the normal to point toward +z, got $facing")
    }

    @Test
    fun `facingCamera returns negative for a triangle wound the other way`() {
        val a = Vec3(0f, 0f, 0f)
        val b = Vec3(0f, 1f, 0f)
        val c = Vec3(1f, 0f, 0f)
        val facing = Projector.facingCamera(a, b, c)
        assertTrue(facing < 0f, "expected the normal to point toward -z, got $facing")
    }
}
