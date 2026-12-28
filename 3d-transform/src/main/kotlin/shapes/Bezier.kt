package shapes

import space.Vec3
import space.times

/** De Casteljau: the point at [t] of the Bezier curve with these control points, found by halving nothing but lines. */
infix fun List<Vec3>.bezier(t: Double): Vec3 =
    if (size == 1) first() else zipWithNext { a, b -> a lerp b at t } bezier t

/** The control points of the derivative, a curve of one degree less. */
val List<Vec3>.derivative: List<Vec3> get() = zipWithNext { a, b -> (size - 1).toDouble() * (b - a) }

/** A bicubic Bezier patch: four rows of four control points. u goes from row to row, v along the rows. */
class Patch(val rows: List<List<Vec3>>) {
    fun point(u: Double, v: Double): Vec3 = rows.map { it bezier v } bezier u

    /** `du cross dv`, of length 1. Where a whole edge of the patch is one point, that is 0; the normal is taken a little beside it. */
    fun normal(u: Double, v: Double): Vec3 {
        val du = rows.map { it bezier v }.derivative bezier u
        val dv = rows.map { it.derivative bezier v } bezier u
        val n = du cross dv
        return if (n.length > 1e-6) n.unit else normal(u + (0.5 - u) * 1e-3, v + (0.5 - v) * 1e-3)
    }

    fun vertex(u: Double, v: Double) = Vertex(point(u, v), normal(u, v))
}
