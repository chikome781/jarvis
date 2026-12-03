package ai.jarvis.core.holo

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Minimal pure-Kotlin 3D vector + rotation math for the holographic avatar
 * head. Deliberately tiny (no external math dependency) and fully unit
 * testable on the JVM (no Android dependency), mirroring the rest of :core.
 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)

    fun length(): Float = sqrt(x * x + y * y + z * z)

    fun normalized(): Vec3 {
        val l = length()
        return if (l < 1e-6f) this else Vec3(x / l, y / l, z / l)
    }

    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x,
    )

    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z

    /** Rotates this point around the Y axis (yaw) by [radians]. */
    fun rotateY(radians: Float): Vec3 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec3((x * c + z * s), y, (-x * s + z * c))
    }

    /** Rotates this point around the X axis (pitch) by [radians]. */
    fun rotateX(radians: Float): Vec3 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec3(x, (y * c - z * s), (y * s + z * c))
    }

    /** Rotates this point around the Z axis (roll) by [radians]. */
    fun rotateZ(radians: Float): Vec3 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec3((x * c - y * s), (x * s + y * c), z)
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
    }
}
