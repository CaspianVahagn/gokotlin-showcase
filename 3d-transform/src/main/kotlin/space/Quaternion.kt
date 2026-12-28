package space

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The quaternion `w + xi + yj + zk`, kept as a number [w] and a vector [v] = (x, y, z), so that `w + v` is a quaternion.
 * One of length 1 is a rotation: `v rotatedBy q`. `q * p` turns by p first, then by q.
 */
value class Quaternion(val w: Double, val v: Vec3) {
    val x: Double get() = v.x
    val y: Double get() = v.y
    val z: Double get() = v.z

    operator fun plus(o: Quaternion) = Quaternion(w + o.w, v + o.v)
    operator fun minus(o: Quaternion) = Quaternion(w - o.w, v - o.v)
    operator fun times(k: Double) = Quaternion(w * k, v * k)
    operator fun div(k: Double) = Quaternion(w / k, v / k)
    operator fun unaryMinus() = Quaternion(-w, -v)

    /** Hamilton's product. It follows from i² = j² = k² = ijk = -1. */
    operator fun times(o: Quaternion): Quaternion =
        w * o.w - (v dot o.v) + (w * o.v + o.w * v + (v cross o.v))

    infix fun dot(o: Quaternion): Double = w * o.w + (v dot o.v)

    /** The rotation backwards. */
    val conjugate: Quaternion get() = Quaternion(w, -v)
    val length: Double get() = sqrt(this dot this)
    val unit: Quaternion get() = this / length

    /** `a slerp b at t`: the even turn from a (t = 0) to b (t = 1), the shorter way round: b and -b are the same rotation. */
    infix fun slerp(o: Quaternion) = Arc(this, if (this dot o < 0.0) -o else o)

    companion object {
        val ONE = 1.0 + Vec3.ZERO
        val I = 1.0.i
        val J = 1.0.j
        val K = 1.0.k
    }
}

/** A number plus a vector is a quaternion. */
operator fun Double.plus(v: Vec3) = Quaternion(this, v)
operator fun Double.plus(q: Quaternion) = Quaternion(this + q.w, q.v)
operator fun Double.times(q: Quaternion): Quaternion = q * this

/** `1.0 + 2.0.i + 3.0.j + 4.0.k` */
val Double.i: Quaternion get() = 0.0 + this * Vec3.RIGHT
val Double.j: Quaternion get() = 0.0 + this * Vec3.UP
val Double.k: Quaternion get() = 0.0 + this * Vec3.FRONT

/** `90.0.degrees`, in radians */
val Double.degrees: Double get() = this * PI / 180.0

/** `angle around axis`: the turn against the clock, seen from the tip of the axis. Around no axis at all nothing turns. */
infix fun Double.around(axis: Vec3): Quaternion =
    if (axis.length < SHORTEST) Quaternion.ONE else cos(this / 2.0) + sin(this / 2.0) * axis.unit

/** q v q*, with v as the quaternion 0 + v; the [q] has length 1. */
infix fun Vec3.rotatedBy(q: Quaternion): Vec3 = (q * (0.0 + this) * q.conjugate).v

/** The shortest rotation that takes the direction [this] to [o]: half way between "no turn" and "twice the turn". */
infix fun Vec3.turnTo(o: Vec3): Quaternion {
    val a = unit
    val b = o.unit
    val q = 1.0 + (a dot b) + (a cross b)
    if (q.length > SHORTEST) return q.unit
    val aside = if (a.x * a.x < 0.5) Vec3.RIGHT else Vec3.UP // opposite directions: half a turn around anything across
    return PI around (a cross aside)
}

/** The great circle between two rotations. */
value class Arc(val a: Quaternion, val b: Quaternion) {
    infix fun at(t: Double): Quaternion {
        val cosθ = a dot b
        if (cosθ > 0.9999) return ((1.0 - t) * a + t * b).unit // nearly the same: sin θ would be nearly 0
        val θ = acos(cosθ)
        return (sin((1.0 - t) * θ) * a + sin(t * θ) * b) / sin(θ)
    }
}

private const val SHORTEST = 1e-9
