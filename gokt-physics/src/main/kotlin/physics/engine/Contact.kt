package physics.engine

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Slower impacts do not bounce (m/s), or a resting body would tremble. */
private const val BOUNCE_FROM = 1.0

/** The fastest that overlapping bodies are pushed apart (m/s). */
private const val MAX_PUSH = 3.0

/** Contacts are springs of this frequency (Hz) and damping: overlap is resolved smoothly instead of in one kick. */
private const val STIFFNESS = 30.0
private const val DAMPING = 10.0

/** The spring of a contact for one step length: the speed that removes an overlap, and how much the impulse gives way. */
value class Spring(val rate: Double, val massScale: Double, val giveWay: Double)

fun springFor(h: Double): Spring {
    val omega = 2.0 * PI * min(STIFFNESS, 0.25 / h)
    val a1 = 2.0 * DAMPING + h * omega
    val a2 = h * omega * a1
    val a3 = 1.0 / (1.0 + a2)
    return Spring(omega / a1, a2 * a3, a3)
}

/** The solver's state of one touching point; the impulses survive from pass to pass (warm starting). */
class ContactPoint {
    var id: Int = 0
    var ra: Vec2 = Vec2.ZERO
    var rb: Vec2 = Vec2.ZERO
    var gap: Double = 0.0
    var normalMass: Double = 0.0
    var tangentMass: Double = 0.0
    var normalImpulse: Double = 0.0
    var tangentImpulse: Double = 0.0
    var strongest: Double = 0.0

    /** The speed along the normal before the solver ran; negative while approaching. */
    var approach: Double = 0.0
}

/** The contact of two bodies whose bounding boxes overlap, with the constraints that keep them apart. */
class Contact(val a: Body, val b: Body) {
    var normal: Vec2 = Vec2.ZERO
        private set
    var count: Int = 0
        private set
    private var points: Array<ContactPoint> = Array(2) { ContactPoint() }
    private var previous: Array<ContactPoint> = Array(2) { ContactPoint() }
    private val friction = sqrt(a.surface.friction * b.surface.friction)
    private val bounce = max(a.surface.bounce, b.surface.bounce)

    /** Whether the bodies push each other; it turns true once per impact. */
    var pressed: Boolean = false
        private set

    val active: Boolean get() = a.active || b.active

    /** Takes over the touching points of [m]; a point that was there before keeps its impulses. */
    internal fun update(m: Manifold, impulseScale: Double) {
        val old = points
        val oldCount = count
        points = previous
        previous = old
        normal = m.normal
        count = m.count
        if (count == 0) pressed = false
        for (i in 0 until count) {
            val t = m.points[i]
            val p = points[i]
            p.id = t.id
            p.ra = t.at - a.pos
            p.rb = t.at - b.pos
            p.gap = t.gap
            p.normalImpulse = 0.0
            p.tangentImpulse = 0.0
            p.strongest = 0.0
            for (k in 0 until oldCount) {
                if (old[k].id == t.id) {
                    p.normalImpulse = old[k].normalImpulse * impulseScale
                    p.tangentImpulse = old[k].tangentImpulse * impulseScale
                }
            }
            p.normalMass = effectiveMass(p, normal)
            p.tangentMass = effectiveMass(p, normal.left)
            p.approach = speed(p) dot normal
        }
    }

    private fun effectiveMass(p: ContactPoint, dir: Vec2): Double {
        val ca = p.ra cross dir
        val cb = p.rb cross dir
        return 1.0 / (a.invMass + b.invMass + a.invInertia * ca * ca + b.invInertia * cb * cb)
    }

    /** The velocity of b relative to a at [p]. */
    private fun speed(p: ContactPoint): Vec2 = b.velocityAt(p.rb) - a.velocityAt(p.ra)

    private fun apply(p: ContactPoint, impulse: Vec2) {
        a.push(-impulse, p.ra)
        b.push(impulse, p.rb)
    }

    internal fun warmStart() {
        for (i in 0 until count) {
            val p = points[i]
            apply(p, normal * p.normalImpulse + normal.left * p.tangentImpulse)
        }
    }

    /**
     * One iteration of sequential impulses over a substep of [h] seconds. With [push] the overlap is resolved too;
     * the second run without it takes the speed out again that pushing added, so a stack gains no energy.
     */
    internal fun solve(h: Double, spring: Spring, push: Boolean) {
        val moved = b.moved - a.moved
        for (i in 0 until count) {
            val p = points[i]
            val gap = p.gap + (moved dot normal) + b.turned * (p.rb cross normal) - a.turned * (p.ra cross normal)
            var bias = 0.0
            var massScale = 1.0
            var giveWay = 0.0
            if (gap > 0.0) {
                bias = gap / h
            } else if (push) {
                bias = max(spring.rate * gap, -MAX_PUSH)
                massScale = spring.massScale
                giveWay = spring.giveWay
            }
            val vn = speed(p) dot normal
            val total = max(p.normalImpulse - p.normalMass * massScale * (vn + bias) - giveWay * p.normalImpulse, 0.0)
            apply(p, normal * (total - p.normalImpulse))
            p.normalImpulse = total
            p.strongest = max(p.strongest, total)
        }
        val tangent = normal.left
        for (i in 0 until count) {
            val p = points[i]
            val limit = friction * p.normalImpulse
            val vt = speed(p) dot tangent
            val total = max(-limit, min(p.tangentImpulse - p.tangentMass * vt, limit))
            apply(p, tangent * (total - p.tangentImpulse))
            p.tangentImpulse = total
        }
    }

    internal fun rebound() {
        if (bounce == 0.0) return
        for (i in 0 until count) {
            val p = points[i]
            if (p.approach > -BOUNCE_FROM || p.strongest == 0.0) continue
            val vn = speed(p) dot normal
            val total = max(p.normalImpulse - p.normalMass * (vn + bounce * p.approach), 0.0)
            apply(p, normal * (total - p.normalImpulse))
            p.normalImpulse = total
        }
    }

    /** The impact speed when the bodies started to push each other in this pass, otherwise 0. */
    internal fun impactSpeed(): Double {
        if (pressed) return 0.0
        var speed = 0.0
        for (i in 0 until count) {
            val p = points[i]
            if (p.strongest > 0.0) {
                pressed = true
                speed = max(speed, -p.approach)
            }
        }
        return speed
    }
}
