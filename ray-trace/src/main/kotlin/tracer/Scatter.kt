package tracer

import geometry.Vec3
import geometry.frameAround
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Schlick's formula: a surface mirrors more, the flatter the light comes in. */
fun fresnel(straight: Color, cosine: Double): Color {
    val m = 1.0 - cosine
    val m2 = m * m
    return straight + m2 * m2 * m * (Color.WHITE - straight)
}

/** A direction around the z axis, more likely the closer to it (by the cosine): chalk. */
fun aroundNormal(rng: Rng): Vec3 {
    val z2 = rng.next()
    val turn = 2.0 * PI * rng.next()
    val r = sqrt(1.0 - z2)
    return Vec3(r * cos(turn), r * sin(turn), sqrt(z2))
}

/**
 * The normal of one of the tiny mirrors (GGX) that a rough surface is made of, among those that [view] sees. Everything is in the frame of
 * the surface. After Dupuy and Benyoub, "Sampling Visible GGX Normals with Spherical Caps", 2023. For alpha = 0 it is the normal itself.
 */
fun tinyMirror(view: Vec3, alpha: Double, rng: Rng): Vec3 {
    val v = Vec3(alpha * view.x, alpha * view.y, view.z).unit
    val turn = 2.0 * PI * rng.next()
    val z = (1.0 - rng.next()) * (1.0 + v.z) - v.z
    val r = sqrt((1.0 - z * z).coerceAtLeast(0.0))
    val h = Vec3(r * cos(turn), r * sin(turn), z) + v
    return Vec3(alpha * h.x, alpha * h.y, h.z).unit
}

/** Smith's formula: the share of the light along [v] that the neighbours of a tiny mirror do not block. */
fun unblocked(v: Vec3, alpha: Double): Double {
    val a2 = alpha * alpha
    val z2 = v.z * v.z
    return 2.0 / (1.0 + sqrt(1.0 + a2 * (1.0 - z2) / z2))
}

/** GGX: how many of the tiny mirrors have the normal [m], per solid angle. */
fun mirrorsWith(m: Vec3, alpha: Double): Double {
    val a2 = alpha * alpha
    val spread = m.z * m.z * (a2 - 1.0) + 1.0
    return a2 / (PI * spread * spread)
}

/**
 * Light that goes on in a [direction] by chance: the [filter] that it passes, and the [density] of the chance per solid angle.
 * A perfect mirror knows only one direction, its density is infinite.
 */
value class Bounce(val direction: Vec3, val filter: Color, val density: Double)

/** What a surface with the [normal] does with the light that leaves it along [view], a direction away from the surface. */
class Surface(normal: Vec3, view: Vec3, private val material: Material) {
    // All directions in here are in the frame of the surface: z is the height above it.
    private val frame = frameAround(normal)
    private val view: Vec3 = (frame toLocal view).above(FLATTEST)
    private val alpha = material.roughness * material.roughness

    /** The light that is not mirrored, and of it what the colour leaves. */
    private val scattered = (Color.WHITE - fresnel(material.mirrored, this.view.z)) * material.scattered

    /** How often a path follows the mirror and not the scattered light. */
    private val shine = fresnel(material.mirrored, this.view.z).luminance.let { it / (it + scattered.luminance) }

    /** One way that the light may have come, or null when it ends in the surface. */
    fun bounce(rng: Rng): Bounce? {
        val mirrors = rng.next() < shine
        val out = if (mirrors) -view reflectedBy tinyMirror(view, alpha, rng) else aroundNormal(rng)
        if (out.z <= 0.0) return null
        if (mirrors && alpha == 0.0) return Bounce(frame toWorld out, fresnel(material.mirrored, view.z) / shine, Double.POSITIVE_INFINITY)
        return along(out)
    }

    /** The same for a given [direction]: black when nothing goes there. */
    infix fun towards(direction: Vec3): Bounce {
        val out = frame toLocal direction
        return if (out.z > 0.0) along(out) else Bounce(direction, Color.BLACK, 0.0)
    }

    private fun along(out: Vec3): Bounce {
        val chalk = out.z / PI
        var density = (1.0 - shine) * chalk
        var light = chalk * scattered
        if (alpha > 0.0) {
            val m = (view + out).unit
            val mirror = mirrorsWith(m, alpha) * unblocked(view, alpha) / (4.0 * view.z)
            density += shine * mirror
            light += mirror * unblocked(out, alpha) * fresnel(material.mirrored, view dot m)
        }
        return Bounce(frame toWorld out, if (density > 0.0) light / density else Color.BLACK, density)
    }
}

/** Never flatter than [z]: rounding puts the edge of a sphere below the horizon. */
private fun Vec3.above(z: Double): Vec3 = if (this.z < z) Vec3(x, y, z) else this

private const val FLATTEST = 1e-6
