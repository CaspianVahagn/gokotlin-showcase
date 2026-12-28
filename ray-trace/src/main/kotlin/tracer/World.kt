package tracer

import geometry.*
import kotlin.math.sqrt

class Thing(val shape: Shape, val paint: Paint)

/** `cube(...) of copper` */
infix fun Shape.of(paint: Paint) = Thing(this, paint)

/** A panel that shines to its front. */
class Lamp(val panel: Panel, val color: Color)

/** The light from outside of the scene. */
class Sky(val horizon: Color, val zenith: Color) {
    infix fun along(direction: Vec3): Color = horizon to zenith mix sqrt(direction.y.coerceAtLeast(0.0))
}

/** The nearest hit of a ray, and what was hit. */
value class Strike(val t: Double, val normal: Vec3, val thing: Thing)

class World(val things: List<Thing>, val lamp: Lamp, val sky: Sky) {
    /** The first thing that [ray] meets. */
    infix fun struckBy(ray: Ray): Strike? {
        var nearest: Strike? = null
        for (thing in things) {
            val hit = thing.shape hitBy ray ?: continue
            if (nearest == null || hit.t < nearest.t) nearest = Strike(hit.t, hit.normal, thing)
        }
        return nearest
    }

    /** Whether nothing stands on the first [distance] of [ray]. */
    fun isFree(ray: Ray, distance: Double): Boolean = things.none { thing ->
        val hit = thing.shape hitBy ray
        hit != null && hit.t < distance
    }

    /**
     * The light that arrives against the direction of [ray], along one random path: the average of many calls solves the rendering equation.
     *
     * The path can find the lamp in two ways: by chance, when a bounce leads into it, and on purpose, by a look from every point at a random point
     * of the lamp. The first is good for mirrors, the second for chalk; [trust] weighs them so that together they count once.
     */
    fun light(ray: Ray, rng: Rng): Color {
        var path = ray
        var filter = Color.WHITE
        var light = Color.BLACK
        var density = Double.POSITIVE_INFINITY // of the last bounce; nobody has looked at the lamp for the camera
        var blurred = false
        for (bounce in 1..MAX_BOUNCES) {
            val strike = this struckBy path
            val glare = lamp.panel hitBy path
            if (glare != null && (strike == null || glare.t < strike.t)) {
                val found = density trust lampDensity(path, glare.t)
                return light + (filter * found * lamp.color).atMost(if (blurred) CAUSTIC else Double.POSITIVE_INFINITY)
            }
            if (strike == null) return light + filter * (sky along path.direction)

            val p = path at strike.t
            val start = p + EPSILON * strike.normal
            val surface = Surface(strike.normal, -path.direction, strike.thing.paint at p)
            light += filter * lampOn(surface, start, rng)

            // What a wide bounce sees in a mirror is a caustic: few paths find it, and they are very bright.
            blurred = blurred || density < WIDE
            val next = surface.bounce(rng) ?: return light
            filter *= next.filter
            density = next.density
            path = start towards next.direction

            // Russian roulette: a path that carries little ends early, the others carry more for it.
            if (bounce > 3) {
                val survives = filter.luminance.coerceAtMost(0.95)
                if (rng.next() >= survives) return light
                filter /= survives
            }
        }
        return light
    }

    /** The look at a random point of the lamp: its light on [surface] at [p]. */
    private fun lampOn(surface: Surface, p: Vec3, rng: Rng): Color {
        val way = lamp.panel.point(rng.next(), rng.next()) - p
        val distance = way.length
        val ray = p towards way
        val bounce = surface towards ray.direction
        val density = lampDensity(ray, distance)
        if (bounce.density == 0.0 || density <= 0.0 || !isFree(ray, distance)) return Color.BLACK
        return (density trust bounce.density) * bounce.density / density * bounce.filter * lamp.color
    }

    /** The chance per solid angle that a look at the lamp goes along [ray], which meets it after [distance]; negative behind the lamp. */
    private fun lampDensity(ray: Ray, distance: Double): Double =
        distance * distance / (lamp.panel.area * (-ray.direction dot lamp.panel.normal))
}

/** Veach's power heuristic: how much to believe what was found with density [this], when it could be found with density [other] too. */
infix fun Double.trust(other: Double): Double {
    if (isInfinite()) return 1.0
    return this * this / (this * this + other * other)
}

private fun Color.atMost(limit: Double): Color = if (luminance > limit) limit / luminance * this else this

private const val MAX_BOUNCES = 16
private const val EPSILON = 1e-6
private const val WIDE = 10.0
private const val CAUSTIC = 2.0
