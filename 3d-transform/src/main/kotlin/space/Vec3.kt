package space

import kotlin.math.sqrt

/**
 * A vector or a point in space: x to the right, y up, z towards the eye. A Go struct value.
 *
 * An infix function binds weaker than `+ - * /` and stronger than `< == ?:`: `a + b dot c` is `(a + b) dot c`.
 */
value class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    operator fun div(k: Double) = Vec3(x / k, y / k, z / k)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    infix fun dot(o: Vec3): Double = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

    val length: Double get() = sqrt(this dot this)

    /** The same direction with length 1. */
    val unit: Vec3 get() = this / length

    /** `a lerp b at t`: the point of the line from a (t = 0) to b (t = 1). */
    infix fun lerp(o: Vec3) = Line(this, o)

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val RIGHT = Vec3(1.0, 0.0, 0.0)
        val UP = Vec3(0.0, 1.0, 0.0)
        val FRONT = Vec3(0.0, 0.0, 1.0)
    }
}

operator fun Double.times(v: Vec3): Vec3 = v * this

value class Line(val a: Vec3, val b: Vec3) {
    infix fun at(t: Double): Vec3 = (1.0 - t) * a + t * b
}
