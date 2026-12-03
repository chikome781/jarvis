package ai.jarvis.core.holo

/**
 * The 468-vertex MediaPipe "canonical face model" mesh (`canonical_face_model.obj`,
 * `v`/`f` lines only — no UVs/normals needed for a wireframe + flat-shaded
 * hologram). Parsing lives here (pure Kotlin) so it is unit testable without
 * Android; [ai.jarvis.app.ui.JarvisAvatarView] loads the .obj text from
 * assets and hands it to [FaceMesh.parse].
 */
data class FaceMesh(
    val vertices: List<Vec3>,
    val triangles: List<Triple<Int, Int, Int>>,
) {
    init {
        require(vertices.isNotEmpty()) { "face mesh has no vertices" }
        require(triangles.isNotEmpty()) { "face mesh has no triangles" }
    }

    /** Average position of a set of landmark indices (e.g. an eyelid contour). */
    fun centroid(indices: List<Int>): Vec3 {
        var sum = Vec3.ZERO
        for (i in indices) sum += vertices[i]
        return sum * (1f / indices.size)
    }

    companion object {
        /**
         * Parses the Wavefront `.obj` text. Faces may be `f a b c`,
         * `f a/t b/t c/t` or `f a/t/n b/t/n c/t/n`; only the vertex index
         * (the first number in each slash group) is used. OBJ indices are
         * 1-based and may be negative (relative to the end); both are
         * normalized to a 0-based index here.
         */
        fun parse(obj: String): FaceMesh {
            val verts = ArrayList<Vec3>()
            val tris = ArrayList<Triple<Int, Int, Int>>()
            for (rawLine in obj.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                when {
                    line.startsWith("v ") -> {
                        val p = line.substring(2).trim().split(Regex("\\s+"))
                        if (p.size >= 3) {
                            verts.add(Vec3(p[0].toFloat(), p[1].toFloat(), p[2].toFloat()))
                        }
                    }
                    line.startsWith("f ") -> {
                        val tokens = line.substring(2).trim().split(Regex("\\s+"))
                        val idx = tokens.map { tok ->
                            val vStr = tok.split('/')[0]
                            val raw = vStr.toInt()
                            if (raw < 0) verts.size + raw else raw - 1
                        }
                        // Fan-triangulate any polygon with >3 vertices (the
                        // canonical model is all triangles, but this keeps
                        // the parser general and crash-proof).
                        for (i in 1 until idx.size - 1) {
                            tris.add(Triple(idx[0], idx[i], idx[i + 1]))
                        }
                    }
                }
            }
            return FaceMesh(verts, tris)
        }
    }

    /** Named MediaPipe FaceMesh landmark groups used to animate the hologram. */
    object Landmarks {
        val NOSE_TIP = 1
        val CHIN_TIP = 152
        val FOREHEAD = 10

        // Subject's right eye (appears on the image-left side, negative x in
        // the canonical model's coordinate space).
        val RIGHT_EYE_UPPER = listOf(246, 161, 160, 159, 158, 157, 173)
        val RIGHT_EYE_LOWER = listOf(33, 7, 163, 144, 145, 153, 154, 155, 133)

        // Subject's left eye (image-right side, positive x).
        val LEFT_EYE_UPPER = listOf(466, 388, 387, 386, 385, 384, 398)
        val LEFT_EYE_LOWER = listOf(263, 249, 390, 373, 374, 380, 381, 382, 362)

        val RIGHT_EYE_ALL = (RIGHT_EYE_UPPER + RIGHT_EYE_LOWER).distinct()
        val LEFT_EYE_ALL = (LEFT_EYE_UPPER + LEFT_EYE_LOWER).distinct()

        val UPPER_LIP_OUTER = listOf(61, 185, 40, 39, 37, 0, 267, 269, 270, 291)
        val LOWER_LIP_OUTER = listOf(61, 146, 91, 181, 84, 17, 314, 405, 321, 291)
        val UPPER_LIP_INNER = listOf(78, 191, 80, 81, 82, 13, 312, 311, 310, 415)
        val LOWER_LIP_INNER = listOf(78, 95, 88, 178, 87, 14, 317, 402, 318, 324)

        val JAW_LINE = listOf(
            127, 234, 93, 132, 58, 172, 136, 150, 149, 176, 148, 152,
            377, 400, 378, 379, 365, 397, 288, 361, 323, 454, 356,
        )

        val FACE_OVAL = listOf(
            10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
            397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
            172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109, 10,
        )
    }
}
