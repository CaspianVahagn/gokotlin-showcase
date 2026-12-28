package physics.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.test.*

private const val DT = 1.0 / 120.0
private val WIDE = Bounds(-100.0, 100.0, -100.0, 100.0)

private fun world(gravity: Vec2 = 0 y -9.81, bounds: Bounds = WIDE) = World(gravity, bounds)

private fun World.floor() = add(Body(Box(20.0, 0.5), 0 y -0.5, fixed = true))

private fun World.run(seconds: Double) = repeat((seconds / DT).toInt()) { step(DT) }

private fun World.momentum(): Vec2 {
    var p = Vec2.ZERO
    for (b in bodies) p += b.velocity * b.mass
    return p
}

/** Kinetic and potential energy. */
private fun World.energy(): Double {
    var e = 0.0
    for (b in bodies) if (!b.fixed) e += b.kineticEnergy - b.mass * (gravity dot b.pos)
    return e
}

private fun assertNear(expected: Double, actual: Double, tolerance: Double, what: String) {
    assertTrue(abs(expected - actual) <= tolerance, "$what: expected $expected +- $tolerance but was $actual")
}

@Test
fun freeCollisionKeepsMomentum() {
    val w = World(Vec2.ZERO, WIDE, spinDamping = 0.0)
    val a = w.add(Body(Circle(0.5), 0 y 0, surface = Surface(density = 2.0, bounce = 0.7)))
    val b = w.add(Body(Box(0.4, 0.6), 3 y 0.3, angle = 0.4))
    val c = w.add(Body(Box(0.5, 0.5), 4.2 y -0.2))
    a.velocity = 6 y 0.5
    b.velocity = -1 y 0
    val before = w.momentum()
    val energy = w.energy()
    w.run(2.0)
    assertTrue(b.spin != 0.0 && c.velocity.length > 0.1, "all of them were hit")
    assertNear(before.x, w.momentum().x, 1e-9, "momentum x")
    assertNear(before.y, w.momentum().y, 1e-9, "momentum y")
    assertTrue(w.energy() < energy, "an impact costs energy")
}

@Test
fun elasticImpactOfEqualBallsSwapsTheSpeeds() {
    val w = World(Vec2.ZERO, WIDE)
    val bouncy = Surface(bounce = 1.0, friction = 0.0)
    val a = w.add(Body(Circle(0.5), 0 y 0, surface = bouncy))
    val b = w.add(Body(Circle(0.5), 2 y 0, surface = bouncy))
    a.velocity = 5 y 0
    w.run(1.0)
    assertNear(0.0, a.velocity.x, 0.01, "first ball stops")
    assertNear(5.0, b.velocity.x, 0.01, "second ball goes on")
}

@Test
fun energyNeverGrowsWithoutBounce() {
    val w = world()
    w.floor()
    for (i in 0 until 12) w.add(Body(Box(0.5, 0.3), (i % 4 * 0.7) y (1.0 + i * 0.8), angle = i * 0.4))
    var lowest = w.energy()
    repeat(600) { tick ->
        w.step(DT)
        val e = w.energy()
        assertTrue(e <= lowest + 0.002 * abs(lowest) + 1e-6, "tick $tick: energy rose from $lowest to $e")
        lowest = minOf(lowest, e)
    }
}

@Test
fun ballComesToRestOnThePlatform() {
    val w = world()
    w.floor()
    val ball = w.add(Body(Circle(0.4), 0 y 2))
    w.run(4.0)
    assertNear(0.4, ball.pos.y, 0.01, "height")
    assertTrue(ball.asleep, "the ball sleeps")
    assertFalse(w.awake, "the world is at rest")
}

@Test
fun stackOfTenBoxesStandsStillForTenSeconds() {
    val w = world()
    w.floor()
    val boxes = List(10) { w.add(Body(Box(0.5, 0.5), 0 y (0.5 + it), surface = Surface(density = 0.6))) }
    var drift = 0.0
    repeat(1200) {
        for (b in boxes) b.wake() // sleep must not hide a creeping stack
        w.step(DT)
        for ((i, b) in boxes.withIndex()) drift = max(drift, (b.pos - Vec2(0.0, 0.5 + i)).length)
    }
    assertTrue(drift < 0.05, "a box moved by $drift m")
    for (b in boxes) assertNear(0.0, b.angle, 0.01, "tilt")
}

@Test
fun boxSlidesDownASteepSlopeAndSticksToAFlatOne() {
    fun travel(slope: Double): Double {
        val w = world()
        w.add(Body(Box(20.0, 0.5), 0 y 0, angle = -slope, fixed = true))
        val up = rotation(-slope).yAxis
        val box = w.add(Body(Box(0.5, 0.5), up * 1.0, angle = -slope))
        w.run(1.0)
        return (box.pos - up * 1.0).length
    }
    // Friction 0.5 holds up to atan(0.5) = 0.46 rad.
    assertTrue(travel(0.35) < 0.02, "it sticks: ${travel(0.35)}")
    // a = g (sin s - 0.5 cos s), s = a / 2
    assertNear(1.31, travel(0.7), 0.1, "it slides")
}

@Test
fun nothingTunnelsAtMaximumSpeed() {
    for (offset in listOf(0.0, 0.13, 0.29, 0.41)) {
        val w = World(Vec2.ZERO, Bounds(-1000.0, 1000.0, -100.0, 100.0))
        val wall = w.add(Body(Box(0.1, 5.0), 10 y 0, fixed = true))
        val ball = w.add(Body(Circle(0.3), offset y 0))
        ball.velocity = Vec2(1e6, 0.0)
        repeat(240) {
            w.step(DT)
            assertTrue(ball.pos.x < wall.pos.x, "ball behind the wall, offset $offset")
        }
        assertTrue(w.maxSpeed(DT) > 34.0, "the cannon's speed is allowed")
    }
}

@Test
fun fastBallMovesAThinBox() {
    val w = World(Vec2.ZERO, WIDE)
    val plate = w.add(Body(Box(0.2, 0.5), 5 y 0))
    w.add(Body(Circle(0.4), 0 y 0, surface = Surface(density = 4.0))).velocity = 34 y 0
    w.run(0.5)
    assertTrue(plate.velocity.x > 20.0, "the box was hit: ${plate.velocity.x}")
}

@Test
fun bodyOutsideTheBoundsIsRemoved() {
    val w = world(bounds = Bounds(-5.0, 5.0, -5.0, 5.0))
    w.floor()
    val falling = w.add(Body(Circle(0.5), 4 y 1))
    falling.velocity = 6 y 0
    var reported = 0
    repeat(240) {
        w.step(DT)
        reported += w.removed.count { it === falling }
    }
    assertTrue(falling.removed)
    assertEquals(1, reported)
    assertEquals(1, w.bodies.size, "only the floor is left")
    assertEquals(0, w.contactCount)
}

@Test
fun removingASupportWakesWhatStoodOnIt() {
    val w = world()
    w.floor()
    val lower = w.add(Body(Box(0.5, 0.5), 0 y 0.5))
    val upper = w.add(Body(Box(0.5, 0.5), 0 y 1.5))
    w.run(2.0)
    assertTrue(upper.asleep)
    w.remove(lower)
    w.run(2.0)
    assertNear(0.5, upper.pos.y, 0.02, "it fell")
}

@Test
fun aHitWakesTheWholeStack() {
    val w = world()
    w.floor()
    val boxes = List(4) { w.add(Body(Box(0.5, 0.5), 0 y (0.5 + it))) }
    w.run(2.0)
    assertTrue(boxes.all { it.asleep })
    w.add(Body(Circle(0.4), -2 y 0.5)).velocity = 15 y 0
    w.run(0.2)
    assertTrue(boxes.none { it.asleep })
}

@Test
fun impactIsReportedOnceWithItsSpeed() {
    val w = world()
    w.floor()
    w.add(Body(Box(0.5, 0.5), 0 y 5.5))
    var speed = 0.0
    var count = 0
    repeat(360) {
        w.step(DT)
        for (i in w.impacts) {
            count++
            speed = max(speed, i.speed)
        }
    }
    assertEquals(1, count)
    assertNear(9.9, speed, 0.2, "sqrt(2 g h)")
}
