package geometry

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A vector or a point in space, y points up. A Go struct value: arithmetic on it allocates nothing.
 *
 * An infix function binds weaker than `+ - * /` and stronger than `< == in ?:`, so `p - o dot n` is `(p - o) dot n` and
 * `a cross b dot c < 0.0` is the sign of a determinant, both without parentheses.
 */
value class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    operator fun div(k: Double) = Vec3(x / k, y / k, z / k)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    infix fun dot(o: Vec3): Double = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

    /** The mirror image of a direction: `d reflectedBy n`, n of length 1. */
    infix fun reflectedBy(n: Vec3): Vec3 = this - 2.0 * (this dot n) * n

    /** A turn around the y axis, against the clock seen from above. */
    infix fun turnedBy(angle: Double) = Vec3(cos(angle) * x + sin(angle) * z, y, cos(angle) * z - sin(angle) * x)

    val length: Double get() = sqrt(this dot this)

    /** The same direction with length 1. */
    val unit: Vec3 get() = this / length

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val RIGHT = Vec3(1.0, 0.0, 0.0)
        val UP = Vec3(0.0, 1.0, 0.0)
        val FRONT = Vec3(0.0, 0.0, 1.0)
    }
}

/** `2.0 * v`, as it is written on paper. */
operator fun Double.times(v: Vec3): Vec3 = v * this
