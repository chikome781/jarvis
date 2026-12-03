package ai.jarvis.core.holo

/**
 * Pure math for projecting the [FaceMesh] into 2D screen space with a simple
 * perspective camera, plus back-to-front triangle depth sorting (painter's
 * algorithm) — everything a software 2D-canvas renderer needs to look like a
 * real rotating 3D head, without an Android/OpenGL dependency so it can be
 * unit tested.
 */
object Projector {

    data class Projected(val x: Float, val y: Float, val depth: Float)

    /**
     * Projects [v] (already transformed into camera space, i.e. rotated and
     * translated so the camera sits at the origin looking down +z) onto a
     * [viewW]x[viewH] viewport centered at ([cx],[cy]) with scale [scale] and
     * perspective strength [focalLength] (bigger = flatter/less perspective).
     */
    fun project(
        v: Vec3,
        cx: Float,
        cy: Float,
        scale: Float,
        focalLength: Float,
    ): Projected {
        val z = v.z + focalLength
        val denom = if (z <= 0.001f) 0.001f else z
        val perspective = focalLength / denom
        return Projected(
            x = cx + v.x * scale * perspective,
            y = cy - v.y * scale * perspective,
            depth = v.z,
        )
    }

    /**
     * Returns triangle indices into [mesh].triangles ordered back-to-front
     * (farthest from the camera first) by average vertex depth of each
     * triangle, in [transformed] space (same indexing as [mesh].vertices).
     */
    fun depthSortedTriangles(mesh: FaceMesh, transformed: List<Vec3>): List<Int> {
        val order = (mesh.triangles.indices).sortedByDescending { i ->
            val (a, b, c) = mesh.triangles[i]
            (transformed[a].z + transformed[b].z + transformed[c].z) / 3f
        }
        return order
    }

    /** Simple flat-shading term: how much a triangle faces the camera (+z), in -1..1. */
    fun facingCamera(a: Vec3, b: Vec3, c: Vec3): Float {
        val normal = (b - a).cross(c - a).normalized()
        return normal.z
    }
}
