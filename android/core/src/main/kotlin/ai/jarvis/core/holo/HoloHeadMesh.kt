package ai.jarvis.core.holo

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Procedurally extends the bare 468-point face mesh with a translucent
 * cranium dome (back/top of the head) and a short neck/collar, so the
 * hologram reads as a complete floating 3D bust rather than a flat mask —
 * the face mesh alone only covers the front of the face.
 *
 * Pure Kotlin + derived entirely from the input mesh's own landmark
 * positions (no hardcoded coordinates), so it is unit testable and adapts to
 * any mesh sharing the canonical 468-point topology.
 */
object HoloHeadMesh {

    /**
     * Returns a new [FaceMesh] = [face] plus a procedural cranium dome and
     * neck/collar, as one continuous vertex/triangle list (cranium and neck
     * triangle indices are offset to point into the merged vertex list).
     */
    fun build(face: FaceMesh, latSteps: Int = 5, lonSteps: Int = 12, neckRings: Int = 2): FaceMesh {
        val ovalPts = FaceMesh.Landmarks.FACE_OVAL.map { face.vertices[it] }
        val minX = ovalPts.minOf { it.x }
        val maxX = ovalPts.maxOf { it.x }
        val headWidth = maxX - minX
        val forehead = face.vertices[FaceMesh.Landmarks.FOREHEAD]
        val chin = face.vertices[FaceMesh.Landmarks.CHIN_TIP]
        val eyeY = (face.centroid(FaceMesh.Landmarks.LEFT_EYE_ALL).y + face.centroid(FaceMesh.Landmarks.RIGHT_EYE_ALL).y) / 2f
        val sideZ = (ovalPts.minOfOrNull { it.z } ?: 0f) // temple/cheek depth, near the sides of the oval

        val radius = headWidth * 0.56f
        val domeCenter = Vec3(0f, (forehead.y + eyeY) / 2f, sideZ)

        val verts = ArrayList<Vec3>(face.vertices)
        val tris = ArrayList<Triple<Int, Int, Int>>(face.triangles)

        // ---- Cranium dome: apex + concentric rings, back hemisphere only ----
        val apexIndex = verts.size
        verts.add(domeCenter + Vec3(0f, radius, 0f))

        val ringStart = IntArray(latSteps + 1)
        ringStart[0] = apexIndex
        for (lat in 1..latSteps) {
            val theta = (PI / 2.0) * (lat.toDouble() / latSteps)
            ringStart[lat] = verts.size
            for (lon in 0..lonSteps) {
                val phi = -PI / 2.0 + PI * (lon.toDouble() / lonSteps)
                val x = radius * sin(theta) * sin(phi)
                val y = radius * cos(theta)
                val z = -radius * sin(theta) * cos(phi)
                verts.add(domeCenter + Vec3(x.toFloat(), y.toFloat(), z.toFloat()))
            }
        }
        // Fan the apex to the first ring.
        for (lon in 0 until lonSteps) {
            val a = apexIndex
            val b = ringStart[1] + lon
            val c = ringStart[1] + lon + 1
            tris.add(Triple(a, b, c))
        }
        // Quad-strip (as two triangles) between consecutive rings.
        for (lat in 1 until latSteps) {
            for (lon in 0 until lonSteps) {
                val a = ringStart[lat] + lon
                val b = ringStart[lat] + lon + 1
                val c = ringStart[lat + 1] + lon
                val d = ringStart[lat + 1] + lon + 1
                tris.add(Triple(a, b, d))
                tris.add(Triple(a, d, c))
            }
        }

        // ---- Neck / collar: a short tapered tube below the jaw ----
        val jaw = FaceMesh.Landmarks.JAW_LINE.map { face.vertices[it] }
        val jawCenterX = jaw.sumOf { it.x.toDouble() }.toFloat() / jaw.size
        val jawMinY = jaw.minOf { it.y }
        val neckTop = jawMinY
        val neckBottom = chin.y - (forehead.y - chin.y) * 0.5f
        val neckTopRadius = headWidth * 0.30f
        val neckBottomRadius = headWidth * 0.46f
        val neckSegments = 14

        var prevRingStart = -1
        for (ring in 0..neckRings) {
            val t = ring.toFloat() / neckRings
            val y = neckTop + (neckBottom - neckTop) * t
            val r = neckTopRadius + (neckBottomRadius - neckTopRadius) * t
            val thisRingStart = verts.size
            for (seg in 0 until neckSegments) {
                val a = PI * (seg.toDouble() / (neckSegments - 1)) - PI / 2.0
                val x = jawCenterX + r * sin(a)
                val z = sideZ * 0.6f - r * 0.35f * cos(a).toFloat()
                verts.add(Vec3(x.toFloat(), y, z))
            }
            if (prevRingStart >= 0) {
                for (seg in 0 until neckSegments - 1) {
                    val a0 = prevRingStart + seg
                    val a1 = prevRingStart + seg + 1
                    val b0 = thisRingStart + seg
                    val b1 = thisRingStart + seg + 1
                    tris.add(Triple(a0, a1, b1))
                    tris.add(Triple(a0, b1, b0))
                }
            }
            prevRingStart = thisRingStart
        }

        return FaceMesh(verts, tris)
    }
}
