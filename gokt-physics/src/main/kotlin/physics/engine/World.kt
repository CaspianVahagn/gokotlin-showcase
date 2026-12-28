package physics.engine

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** The region in which bodies live. */
class Bounds(val left: Double, val right: Double, val bottom: Double, val top: Double) {
    operator fun contains(p: Vec2): Boolean = p.x >= left && p.x <= right && p.y >= bottom && p.y <= top
}

/** Two bodies that started to push each other, and how fast they met (m/s). */
value class Impact(val a: Body, val b: Body, val speed: Double)

/** Solver steps per collision pass. */
private const val SUBSTEPS = 4

/** At most this many collision passes per tick; [World.maxSpeed] follows from it. */
private const val MAX_PASSES = 8

private const val SLEEP_AFTER = 0.5
private const val SLEEP_SPEED = 0.05

/**
 * The simulation: [step] moves every body on by one tick. A world is not safe for concurrent use: one goroutine
 * owns it (see physics.sim.Simulation).
 */
class World(val gravity: Vec2, val bounds: Bounds, val spinDamping: Double = 0.1) {
    val bodies = mutableListOf<Body>()

    /** What happened in the last [step]. */
    val impacts = mutableListOf<Impact>()
    val removed = mutableListOf<Body>()

    private val byLeftEdge = mutableListOf<Body>()
    private val contacts = mutableListOf<Contact>()
    private val pairs = mutableMapOf<Int, Contact>()
    private val manifold = Manifold()
    private var nextId = 1
    private var lastSubstep = 0.0
    private var thinnest = 1.0

    /** Whether something moves; a step of a world at rest does nothing. */
    val awake: Boolean get() = bodies.any { it.active }

    val contactCount: Int get() = contacts.size

    fun add(body: Body): Body {
        body.id = nextId
        nextId++
        body.updateBounds()
        thinnest = if (bodies.isEmpty()) body.shape.thickness else min(thinnest, body.shape.thickness)
        bodies.add(body)
        byLeftEdge.add(body)
        return body
    }

    fun remove(body: Body) {
        body.removed = true
        sweepRemoved()
    }

    fun clear() {
        for (b in bodies) b.removed = true
        sweepRemoved()
    }

    /** The highest speed (m/s) a body may have with ticks of [dt] seconds; faster ones are slowed down to it. */
    fun maxSpeed(dt: Double): Double = MAX_PASSES * travelPerPass() / dt

    /** A body that moves at most half the thinnest shape between two collision passes cannot get through one. */
    private fun travelPerPass(): Double = thinnest / 2.0

    /** One tick of [dt] seconds. Fast bodies split it into several collision passes. */
    fun step(dt: Double) {
        impacts.clear()
        removed.clear()
        if (!awake) return
        val passes = passesFor(dt)
        repeat(passes) { pass(dt / passes) }
        dropOutside()
        updateSleep(dt)
    }

    private fun passesFor(dt: Double): Int {
        val limit = maxSpeed(dt)
        var fastest = 0.0
        for (b in bodies) {
            if (!b.active) continue
            val v = b.velocity.length
            if (v > limit) b.velocity = b.velocity * (limit / v)
            fastest = max(fastest, min(v, limit))
        }
        return max(1, min(ceil(fastest * dt / travelPerPass()).toInt(), MAX_PASSES))
    }

    private fun pass(dt: Double) {
        for (b in bodies) if (b.active) b.updateBounds()
        findPairs()

        val h = dt / SUBSTEPS
        val impulseScale = if (lastSubstep > 0.0) h / lastSubstep else 1.0
        lastSubstep = h
        for (c in contacts) {
            if (!c.active) continue
            collide(c.a, c.b, manifold)
            c.update(manifold, impulseScale)
        }

        for (b in bodies) {
            b.moved = Vec2.ZERO
            b.turned = 0.0
        }
        val spring = springFor(h)
        repeat(SUBSTEPS) {
            for (b in bodies) if (b.active) b.accelerate(gravity, spinDamping, h)
            for (c in contacts) if (c.active) c.warmStart()
            for (c in contacts) if (c.active) c.solve(h, spring, true)
            for (b in bodies) if (b.active) b.move(h)
            for (c in contacts) if (c.active) c.solve(h, spring, false)
        }
        for (c in contacts) {
            if (!c.active) continue
            c.rebound()
            val speed = c.impactSpeed()
            if (speed > 0.0) impacts.add(Impact(c.a, c.b, speed))
        }
    }

    /** Broad phase: sort the bodies by their left edge, sweep once, and keep a [Contact] per overlapping pair. */
    private fun findPairs() {
        contacts.retainAll { c ->
            val keep = !c.active || c.a.touchesBounds(c.b)
            if (!keep) pairs.remove(pairKey(c.a, c.b))
            keep
        }
        // The order hardly changes between two passes: an insertion sort is almost free.
        for (i in 1 until byLeftEdge.size) {
            val b = byLeftEdge[i]
            var k = i - 1
            while (k >= 0 && byLeftEdge[k].minX > b.minX) {
                byLeftEdge[k + 1] = byLeftEdge[k]
                k--
            }
            byLeftEdge[k + 1] = b
        }
        for (i in 0 until byLeftEdge.size) {
            val p = byLeftEdge[i]
            for (k in i + 1 until byLeftEdge.size) {
                val q = byLeftEdge[k]
                if (q.minX > p.maxX) break
                if (p.minY > q.maxY || q.minY > p.maxY || !(p.active || q.active)) continue
                val key = pairKey(p, q)
                if (key in pairs) continue
                val c = if (p.id < q.id) Contact(p, q) else Contact(q, p)
                pairs[key] = c
                contacts.add(c)
            }
        }
    }

    private fun pairKey(p: Body, q: Body): Int = (min(p.id, q.id) shl 32) or max(p.id, q.id)

    private fun dropOutside() {
        for (b in bodies) if (!b.fixed && b.pos !in bounds) b.removed = true
        sweepRemoved()
    }

    private fun sweepRemoved() {
        if (bodies.none { it.removed }) return
        contacts.retainAll { c ->
            val gone = c.a.removed || c.b.removed
            if (gone) {
                pairs.remove(pairKey(c.a, c.b))
                c.a.wake()
                c.b.wake()
            }
            !gone
        }
        for (b in bodies) if (b.removed) removed.add(b)
        bodies.removeAll { it.removed }
        byLeftEdge.removeAll { it.removed }
    }

    /** Bodies that touch form an island; it falls asleep when all of it has been at rest for a while, and wakes as a whole. */
    private fun updateSleep(dt: Double) {
        for (i in 0 until bodies.size) {
            val b = bodies[i]
            b.island = i
            if (b.active) {
                val resting = (b.velocity dot b.velocity) < SLEEP_SPEED * SLEEP_SPEED && b.spin * b.spin < SLEEP_SPEED * SLEEP_SPEED
                b.restingFor = if (resting) b.restingFor + dt else 0.0
            }
        }
        for (c in contacts) {
            if (c.count == 0 || c.a.fixed || c.b.fixed) continue
            val a = root(c.a)
            val b = root(c.b)
            // The lowest index is the root, and the root carries the shortest rest of its island.
            val rest = min(a.restingFor, b.restingFor)
            if (a.island < b.island) b.island = a.island else a.island = b.island
            root(a).restingFor = rest
        }
        for (b in bodies) {
            if (b.fixed) continue
            if (root(b).restingFor >= SLEEP_AFTER) {
                b.asleep = true
                b.velocity = Vec2.ZERO
                b.spin = 0.0
            } else if (b.asleep) {
                b.wake()
            }
        }
    }

    private fun root(b: Body): Body {
        var r = b
        while (bodies[r.island] !== r) r = bodies[r.island]
        return r
    }
}
