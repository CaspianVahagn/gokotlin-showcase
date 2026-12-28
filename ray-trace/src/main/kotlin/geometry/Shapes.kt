package geometry

import kotlin.math.sqrt

/** Something that a ray can hit from outside. */
sealed interface Shape {
    /** The point where [ray] enters the shape, or null: `sphere hitBy ray`. */
    infix fun hitBy(ray: Ray): Hit?
}

/** All points p with `|p - center| = radius`. */
class Sphere(val center: Vec3, val radius: Double) : Shape {
    override fun hitBy(ray: Ray): Hit? {
        // |o + t d - c|² = r² with |d| = 1 is t² + 2 b t + c = 0
        val o = ray.origin - center
        val b = o dot ray.direction
        val c = (o dot o) - radius * radius
        val discriminant = b * b - c
        if (discriminant < 0.0) return null
        val t = -b - sqrt(discriminant)
        return if (t > 0.0) Hit(t, ((ray at t) - center) / radius) else null
    }
}

/** All points p with `p dot normal = offset`; the normal has length 1 and points out of the half space below the plane. */
value class Plane(val normal: Vec3, val offset: Double) : Shape {
    /** How far [p] is above the plane. */
    infix fun distanceTo(p: Vec3): Double = (p dot normal) - offset

    override fun hitBy(ray: Ray): Hit? {
        val height = this distanceTo ray.origin
        val sinking = -ray.direction dot normal
        return if (height > 0.0 && sinking > 0.0) Hit(height / sinking, normal) else null
    }
}

/** `normal through point`: the plane through a point; the normal may have any length. */
infix fun Vec3.through(p: Vec3): Plane = Plane(unit, p dot unit)

/** What lies below all of its [faces]: a cube, a pyramid, any body without dents. */
class Convex(val faces: List<Plane>) : Shape {
    override fun hitBy(ray: Ray): Hit? {
        var enter = 0.0
        var leave = Double.POSITIVE_INFINITY
        var normal = Vec3.ZERO
        for (face in faces) {
            val height = face distanceTo ray.origin
            val sinking = -ray.direction dot face.normal
            when {
                sinking > 0.0 -> if (height / sinking > enter) {
                    enter = height / sinking
                    normal = face.normal
                }
                sinking < 0.0 -> leave = minOf(leave, height / sinking)
                height > 0.0 -> return null // beside the face, for ever
            }
            if (enter >= leave) return null
        }
        return if (enter > 0.0) Hit(enter, normal) else null
    }
}

/** A cube that stands on [base], turned by [yaw]. */
fun cube(base: Vec3, side: Double, yaw: Double = 0.0): Convex {
    val center = base + side / 2 * Vec3.UP
    val outwards = listOf(Vec3.RIGHT, -Vec3.RIGHT, Vec3.UP, -Vec3.UP, Vec3.FRONT, -Vec3.FRONT)
    return Convex(outwards.map { it turnedBy yaw }.map { it through center + side / 2 * it })
}

/** A pyramid with a square base around [base], turned by [yaw]. */
fun pyramid(base: Vec3, side: Double, height: Double, yaw: Double = 0.0): Convex {
    val apex = base + height * Vec3.UP
    val outwards = listOf(Vec3.RIGHT, -Vec3.RIGHT, Vec3.FRONT, -Vec3.FRONT).map { it turnedBy yaw }
    return Convex(outwards.map { height * it + side / 2 * Vec3.UP through apex } + (-Vec3.UP through base))
}

/** The parallelogram `corner + u * a + v * b` with u and v from 0 to 1, seen only from the side of [normal]. */
class Panel(val corner: Vec3, val a: Vec3, val b: Vec3) : Shape {
    val normal: Vec3 = (a cross b).unit
    val area: Double = (a cross b).length

    fun point(u: Double, v: Double): Vec3 = corner + u * a + v * b

    override fun hitBy(ray: Ray): Hit? {
        // corner + u a + v b = o + t d, solved with Cramer's rule
        val determinant = a cross b dot -ray.direction
        if (determinant <= 0.0) return null
        val o = ray.origin - corner
        val u = o cross b dot -ray.direction
        val v = a cross o dot -ray.direction
        val t = a cross b dot o
        val inside = u >= 0.0 && v >= 0.0 && u <= determinant && v <= determinant
        return if (inside && t > 0.0) Hit(t / determinant, normal) else null
    }
}

/** A square panel around [center] that looks at the point [facing]. */
fun squarePanel(center: Vec3, facing: Vec3, side: Double): Panel {
    val frame = frameAround((facing - center).unit)
    val a = side * frame.s
    val b = side * frame.t
    return Panel(center - (a + b) / 2.0, a, b)
}
