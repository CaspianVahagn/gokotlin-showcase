package physics.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.*

private fun near(expected: Double, actual: Double, tolerance: Double = 1e-9, what: String = "") {
    assertTrue(abs(expected - actual) <= tolerance, "$what expected $expected but was $actual")
}

private fun touch(a: Body, b: Body) = Manifold().also { collide(a, b, it) }

private fun box(at: Vec2, angle: Double = 0.0, hw: Double = 0.5, hh: Double = 0.5) = Body(Box(hw, hh), at, angle)

private fun ball(at: Vec2, radius: Double = 0.5) = Body(Circle(radius), at)

@Test
fun circlesTouchOnTheLineBetweenTheirCentres() {
    val m = touch(ball(0 y 0), ball(0.6 y 0.6, radius = 0.4))
    assertEquals(1, m.count)
    near(sqrt(0.5), m.normal.x)
    near(0.6 * sqrt(2.0) - 0.9, m.points[0].gap)
}

@Test
fun circlesApartDoNotTouch() {
    assertEquals(0, touch(ball(0 y 0), ball(1.1 y 0)).count)
}

@Test
fun concentricCirclesStillHaveANormal() {
    near(1.0, touch(ball(0 y 0), ball(0 y 0)).normal.length)
}

@Test
fun circleOnTheFaceOfABox() {
    val m = touch(box(0 y 0), ball(0.2 y 0.9))
    assertEquals(1, m.count)
    near(1.0, m.normal.y)
    near(-0.1, m.points[0].gap)
}

@Test
fun circleAtTheCornerOfABoxIsPushedAlongTheDiagonal() {
    val m = touch(box(0 y 0), ball(0.8 y 0.8))
    assertEquals(1, m.count)
    near(sqrt(0.5), m.normal.x)
    near(0.3 * sqrt(2.0) - 0.5, m.points[0].gap)
}

@Test
fun circleBeyondTheCornerDoesNotTouch() {
    // The bounding boxes overlap, the shapes do not.
    assertEquals(0, touch(box(0 y 0), ball(0.9 y 0.9)).count)
}

@Test
fun centreInsideTheBoxLeavesThroughTheNearestFace() {
    val m = touch(box(0 y 0), ball(0.4 y 0.1))
    near(1.0, m.normal.x)
    near(-0.6, m.points[0].gap)
}

@Test
fun orderOfTheBodiesOnlyTurnsTheNormal() {
    val b = box(0 y 0, angle = 0.3)
    val c = ball(0.7 y 0.4)
    val m = touch(b, c)
    val n = touch(c, b)
    near(-m.normal.x, n.normal.x)
    near(-m.normal.y, n.normal.y)
    near(m.points[0].gap, n.points[0].gap)
    near(m.points[0].at.x, n.points[0].at.x)
}

@Test
fun boxesFaceToFaceTouchInTwoPoints() {
    val m = touch(box(0 y 0), box(0.3 y 0.95))
    assertEquals(2, m.count)
    near(1.0, m.normal.y)
    near(-0.05, m.points[0].gap)
    near(-0.05, m.points[1].gap)
    // Only the common part of the faces, -0.2 to 0.5.
    val xs = listOf(m.points[0].at.x, m.points[1].at.x).sorted()
    near(-0.2, xs[0])
    near(0.5, xs[1])
}

@Test
fun boxOnItsCornerTouchesInOnePoint() {
    val m = touch(box(0 y 0), box(0.1 y (0.5 + sqrt(0.5) - 0.01), angle = PI / 4))
    assertEquals(1, m.count)
    near(1.0, m.normal.y)
    near(-0.01, m.points[0].gap)
    near(0.1, m.points[0].at.x)
}

@Test
fun turnedBoxesSeparatedOnlyByAnAxisOfTheSecond() {
    // The corner of a points at the face of b: the axes of a do not separate them, an axis of b does.
    val apart = touch(box(0 y 0), box(1.0 y 1.0, angle = PI / 4))
    assertEquals(0, apart.count)
    val m = touch(box(0 y 0), box(0.84 y 0.84, angle = PI / 4))
    assertEquals(1, m.count)
    near(sqrt(0.5), m.normal.x)
    near(0.84 * sqrt(2.0) - 0.5 - sqrt(0.5), m.points[0].gap)
}

@Test
fun normalAlwaysPointsFromTheFirstBodyToTheSecond() {
    for (i in 0 until 48) {
        val direction = rotation(i * PI / 24).xAxis
        for (turn in 0..5) {
            val a = box(0 y 0, angle = turn * 0.3, hw = 0.8, hh = 0.3)
            val b = box(direction * 0.5, angle = turn * 0.7, hw = 0.4, hh = 0.6)
            val m = touch(a, b)
            assertTrue(m.count > 0, "overlapping boxes touch ($i, $turn)")
            assertTrue((m.normal dot direction) > 0.0, "normal of ($i, $turn)")
            near(1.0, m.normal.length)
        }
    }
}

@Test
fun containedBoxIsPushedOut() {
    val m = touch(box(0 y 0, hw = 2.0, hh = 2.0), box(1.2 y 0.1, hw = 0.2, hh = 0.2))
    assertEquals(2, m.count)
    near(1.0, m.normal.x)
    near(-1.0, m.points[0].gap)
}
