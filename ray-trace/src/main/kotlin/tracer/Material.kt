package tracer

import geometry.Vec3
import kotlin.math.floor

/** What the points of a surface are made of: `paint at p`. */
fun interface Paint {
    infix fun at(p: Vec3): Material
}

/**
 * [metal] tints what it mirrors and has no colour of its own; anything else (paint, stone, plastic) mirrors 4 % and scatters the rest in its [color].
 * [roughness] 0 is a perfect mirror, 1 is chalk.
 */
data class Material(val color: Color, val roughness: Double = 0.5, val metal: Boolean = false) : Paint {
    override fun at(p: Vec3): Material = this

    /** `copper rough 0.3` */
    infix fun rough(roughness: Double): Material = copy(roughness = roughness)

    /** The share of the light that is mirrored when it comes straight from above. */
    val mirrored: Color get() = if (metal) color else gray(0.04)

    /** The colour of what is not mirrored but scattered to all sides. */
    val scattered: Color get() = if (metal) Color.BLACK else color
}

fun metal(r: Double, g: Double, b: Double) = Material(Color(r, g, b), metal = true)

/** Squares of [size] on the ground, in turn [even] and [odd]. */
class Checkerboard(val even: Material, val odd: Material, val size: Double = 1.0) : Paint {
    override fun at(p: Vec3): Material {
        val square = floor(p.x / size) + floor(p.z / size)
        return if (square % 2.0 == 0.0) even else odd
    }
}
