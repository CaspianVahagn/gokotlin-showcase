package physics.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min

sealed interface Shape {
    val area: Double

    /** The moment of inertia about the centre, per unit of mass. */
    val inertia: Double

    /** Half of the smallest width: how far a body may travel before it can pass through this shape. */
    val thickness: Double
}

class Circle(val radius: Double) : Shape {
    override val area: Double get() = PI * radius * radius
    override val inertia: Double get() = radius * radius / 2.0
    override val thickness: Double get() = radius
}

/** A box given by its half extents. */
class Box(val hw: Double, val hh: Double) : Shape {
    override val area: Double get() = 4.0 * hw * hh
    override val inertia: Double get() = (hw * hw + hh * hh) / 3.0
    override val thickness: Double get() = min(hw, hh)
}

/** Mass per area, Coulomb friction, and the share of the impact speed that a bounce keeps. */
class Surface(val density: Double = 1.0, val friction: Double = 0.5, val bounce: Double = 0.0)

/**
 * A rigid body. A [fixed] body has no velocity and infinite mass. [tag] belongs to the user of the engine.
 * Bodies are owned by the goroutine that steps their [World].
 */
class Body(
    val shape: Shape,
    var pos: Vec2,
    var angle: Double = 0.0,
    val surface: Surface = Surface(),
    val fixed: Boolean = false,
    val tag: Any? = null,
) {
    /** Set by [World.add]; bodies are numbered in the order of their creation. */
    var id: Int = 0
        internal set

    var velocity: Vec2 = Vec2.ZERO

    /** Angular velocity, radians per second, counterclockwise. */
    var spin: Double = 0.0

    val mass: Double = shape.area * surface.density
    val inertia: Double = mass * shape.inertia
    val invMass: Double = if (fixed) 0.0 else 1.0 / mass
    val invInertia: Double = if (fixed) 0.0 else 1.0 / inertia

    var rot: Rot = rotation(angle)
        internal set
    var asleep: Boolean = false
        internal set
    var removed: Boolean = false
        internal set

    /** Neither fixed nor asleep: the solver moves it. */
    val active: Boolean get() = !fixed && !asleep

    // Movement since the contacts of this pass were found: the solver updates their separation with it.
    internal var moved: Vec2 = Vec2.ZERO
    internal var turned: Double = 0.0

    internal var restingFor: Double = 0.0
    internal var island: Int = 0

    // Bounding box, grown by the contact margin.
    internal var minX: Double = 0.0
    internal var maxX: Double = 0.0
    internal var minY: Double = 0.0
    internal var maxY: Double = 0.0

    val kineticEnergy: Double get() = if (fixed) 0.0 else 0.5 * (mass * (velocity dot velocity) + inertia * spin * spin)

    /** The velocity of the point at [r] from the centre. */
    fun velocityAt(r: Vec2): Vec2 = Vec2(velocity.x - spin * r.y, velocity.y + spin * r.x)

    /** Applies the impulse [p] at [r] from the centre. */
    fun push(p: Vec2, r: Vec2) {
        velocity += p * invMass
        spin += (r cross p) * invInertia
    }

    /** Keeps the body from sleeping for a while; call it after a change of [velocity] or [spin] from outside. */
    fun wake() {
        asleep = false
        restingFor = 0.0
    }

    internal fun accelerate(gravity: Vec2, spinDamping: Double, h: Double) {
        velocity += gravity * h
        spin *= 1.0 / (1.0 + h * spinDamping)
    }

    internal fun move(h: Double) {
        val d = velocity * h
        val a = spin * h
        pos += d
        moved += d
        angle += a
        turned += a
        rot = rotation(angle)
    }

    internal fun updateBounds() {
        val s = shape
        val ex: Double
        val ey: Double
        when (s) {
            is Circle -> {
                ex = s.radius
                ey = s.radius
            }
            is Box -> {
                ex = abs(rot.c) * s.hw + abs(rot.s) * s.hh
                ey = abs(rot.s) * s.hw + abs(rot.c) * s.hh
            }
        }
        minX = pos.x - ex - MARGIN
        maxX = pos.x + ex + MARGIN
        minY = pos.y - ey - MARGIN
        maxY = pos.y + ey + MARGIN
    }

    internal fun touchesBounds(o: Body): Boolean = minX <= o.maxX && o.minX <= maxX && minY <= o.maxY && o.minY <= maxY
}
