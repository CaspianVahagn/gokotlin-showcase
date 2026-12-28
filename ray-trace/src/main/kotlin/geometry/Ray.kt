package geometry

/** The half line `origin + t * direction` with t > 0; the direction has length 1. */
value class Ray(val origin: Vec3, val direction: Vec3) {
    infix fun at(t: Double): Vec3 = origin + t * direction
}

/** `p towards d`: the ray from p in the direction d. */
infix fun Vec3.towards(direction: Vec3) = Ray(this, direction.unit)

/** Where a ray enters a shape: `ray at t`, with the normal of the surface there. */
value class Hit(val t: Double, val normal: Vec3)

/** An orthonormal basis around the normal [n], in which n is the z axis. */
value class Frame(val s: Vec3, val t: Vec3, val n: Vec3) {
    infix fun toWorld(v: Vec3): Vec3 = v.x * s + v.y * t + v.z * n
    infix fun toLocal(v: Vec3) = Vec3(v dot s, v dot t, v dot n)
}

fun frameAround(n: Vec3): Frame {
    val aside = if (n.y * n.y < 0.5) Vec3.UP else Vec3.RIGHT
    val s = (aside cross n).unit
    return Frame(s, n cross s, n)
}
