package geometry

import kotlin.math.PI
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

private val a = Vec3(1.0, 2.0, 3.0)
private val b = Vec3(4.0, -5.0, 6.0)
private val c = Vec3(-7.0, 8.0, 10.0)

fun assertNear(expected: Vec3, actual: Vec3, tolerance: Double = 1e-9) =
    assertTrue((expected - actual).length <= tolerance, "expected $expected but was $actual")

fun assertNear(expected: Double, actual: Double, tolerance: Double = 1e-9) =
    assertTrue(abs(expected - actual) <= tolerance, "expected $expected but was $actual")

fun Random.direction() = Vec3(nextDouble(-1.0, 1.0), nextDouble(-1.0, 1.0), nextDouble(-1.0, 1.0) + 1e-3).unit

/** Named infix functions bind weaker than arithmetic and a sign... */
@Test
fun arithmeticComesBeforeInfix() {
    assertEquals((a + b).dot(c), a + b dot c)
    assertEquals(a.dot(b + c), a dot b + c)
    assertEquals(a.dot(b - c), a dot b - c)
    assertEquals((2.0 * a).dot(b), 2.0 * a dot b)
    assertEquals(a.dot(b * 2.0), a dot b * 2.0)
    assertEquals((-a).dot(b), -a dot b)
    assertEquals(a.cross(b / 2.0), a cross b / 2.0)
    assertNotEquals(a dot b + c, (a dot b) + 1.0)
}

/** ...and stronger than comparisons, `in`, `?:`, `&&` and `==`. */
@Test
fun infixComesBeforeComparisons() {
    assertTrue(a dot b == 12.0)
    assertTrue(a dot b != b dot c)
    assertTrue(b dot c < a dot b)
    assertTrue(a dot b in 11.5..12.5)
    assertTrue(a dot b > 0.0 && c dot a > 0.0 || a dot a < 0.0)
    val none: Double? = null
    assertEquals(12.0, none ?: a dot b)
}

@Test
fun infixGoesFromLeftToRight() {
    assertEquals((a.cross(b)).dot(c), a cross b dot c)
    assertEquals((a.cross(b)).cross(c), a cross b cross c)
    assertNotEquals(a cross (b cross c), a cross b cross c)
    val (product, name) = a dot b to "dot"
    assertEquals(12.0, product)
    assertEquals("dot", name)
}

@Test
fun dotAndCross() {
    assertEquals(12.0, a dot b)
    assertEquals(Vec3(27.0, 6.0, -13.0), a cross b)
    assertEquals(Vec3.FRONT, Vec3.RIGHT cross Vec3.UP)
    val random = Random(1)
    repeat(1000) {
        val u = random.direction()
        val v = random.direction()
        val w = random.direction()
        assertNear(0.0, u cross v dot u)
        assertNear(0.0, u cross v dot v)
        assertEquals(u cross v, -(v cross u))
        assertNear(1.0, ((u cross v) dot (u cross v)) + (u dot v) * (u dot v)) // Lagrange: sin² + cos²
        assertNear(u cross v dot w, u dot (v cross w))
        assertNear(v * (u dot w) - w * (u dot v), u cross (v cross w)) // bac - cab
    }
}

@Test
fun reflectionKeepsLengthAndAngle() {
    assertNear(Vec3(1.0, 1.0, 0.0), Vec3(1.0, -1.0, 0.0) reflectedBy Vec3.UP)
    val random = Random(2)
    repeat(1000) {
        val d = 3.0 * random.direction()
        val n = random.direction()
        val r = d reflectedBy n
        assertNear(d.length, r.length)
        assertNear(d dot n, -(r dot n))
        assertNear(d, r reflectedBy n)
    }
}

@Test
fun turnsAreRigid() {
    assertNear(Vec3.RIGHT, Vec3.FRONT turnedBy PI / 2)
    assertNear(a, a turnedBy 0.7 turnedBy -0.7)
    assertNear(a dot b, (a turnedBy 0.7) dot (b turnedBy 0.7))
    assertNear((a cross b) turnedBy 0.7, (a turnedBy 0.7) cross (b turnedBy 0.7))
}

@Test
fun aFrameIsOrthonormalAndGoesBothWays() {
    val random = Random(3)
    for (n in listOf(Vec3.UP, -Vec3.UP, Vec3.RIGHT, -Vec3.FRONT) + List(1000) { random.direction() }) {
        val frame = frameAround(n)
        assertNear(1.0, frame.s cross frame.t dot n)
        assertNear(0.0, frame.s dot frame.t)
        assertNear(n, frame toWorld Vec3.FRONT)
        assertNear(a, frame toWorld (frame toLocal a))
    }
}
