package space

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.*

private val one = Quaternion.ONE
private val i = Quaternion.I
private val j = Quaternion.J
private val k = Quaternion.K
private val x = Vec3.RIGHT
private val y = Vec3.UP
private val z = Vec3.FRONT

private fun assertNear(expected: Vec3, actual: Vec3, tolerance: Double = 1e-12) =
    assertTrue((expected - actual).length <= tolerance, "expected $expected but was $actual")

private fun assertNear(expected: Quaternion, actual: Quaternion, tolerance: Double = 1e-12) =
    assertTrue((expected - actual).length <= tolerance, "expected $expected but was $actual")

private fun assertNear(expected: Double, actual: Double, tolerance: Double = 1e-12) =
    assertTrue(abs(expected - actual) <= tolerance, "expected $expected but was $actual")

private fun Random.vector() = Vec3(nextDouble(-1.0, 1.0), nextDouble(-1.0, 1.0), nextDouble(-1.0, 1.0) + 1e-3)
private fun Random.turn() = nextDouble(-2.0 * PI, 2.0 * PI) around vector()

/** The table that Hamilton cut into Brougham Bridge. */
@Test
fun hamiltonsRules() {
    // Exact values: 1 and 0 are never rounded. `==` takes -0.0 for another number than 0.0, so the differences are compared.
    for ((product, expected) in listOf(
        i * i to -one, j * j to -one, k * k to -one, i * j * k to -one,
        i * j to k, j * k to i, k * i to j,
        j * i to -k, k * j to -i, i * k to -j,
        one * i to i, i * one to i,
    )) assertEquals(0.0, (product - expected).length, "$product is not $expected")
}

@Test
fun aQuaternionIsWrittenAsOnPaper() {
    val q = 1.0 + 2.0.i + 3.0.j + 4.0.k
    assertEquals(1.0, q.w)
    assertEquals(2.0, q.x)
    assertEquals(3.0, q.y)
    assertEquals(4.0, q.z)
    assertEquals(1.0 + Vec3(2.0, 3.0, 4.0), q)
    assertEquals(sqrt(30.0), q.length)
    // q q* = |q|², a plain number
    assertEquals(30.0 + Vec3.ZERO, q * q.conjugate)
    // Worked out by hand: (1 + 2i + 3j + 4k)(5 + 6i + 7j + 8k)
    assertEquals(-60.0 + 12.0.i + 30.0.j + 24.0.k, q * (5.0 + 6.0.i + 7.0.j + 8.0.k))
}

@Test
fun theProductIsAssociativeAndNotCommutative() {
    val random = Random(1)
    repeat(1000) {
        val a = random.turn()
        val b = random.turn()
        val c = random.turn()
        assertNear(a * b * c, a * (b * c))
        assertNear((a * b).conjugate, b.conjugate * a.conjugate)
        assertNear(a.length * b.length, (a * b).length)
    }
    val a = 1.0 around x
    val b = 1.0 around y
    assertTrue((a * b - b * a).length > 0.1)
}

@Test
fun quarterTurnsAroundTheAxes() {
    val quarter = 90.0.degrees
    assertNear(z, y rotatedBy (quarter around x))
    assertNear(-y, z rotatedBy (quarter around x))
    assertNear(x, z rotatedBy (quarter around y))
    assertNear(-z, x rotatedBy (quarter around y))
    assertNear(y, x rotatedBy (quarter around z))
    assertNear(-x, y rotatedBy (quarter around z))
    for (axis in listOf(x, y, z)) assertNear(axis, axis rotatedBy (quarter around axis))
    // The space diagonal goes through three corners' axes: a third of a turn moves x to y to z to x.
    val third = 120.0.degrees around x + y + z
    assertNear(y, x rotatedBy third)
    assertNear(z, y rotatedBy third)
    assertNear(x, z rotatedBy third)
}

@Test
fun aRotationKeepsLengthsAndAngles() {
    val random = Random(2)
    repeat(1000) {
        val q = random.turn()
        val a = random.vector()
        val b = random.vector()
        assertNear(1.0, q.length)
        assertNear(a.length, (a rotatedBy q).length)
        assertNear(a dot b, (a rotatedBy q) dot (b rotatedBy q))
        assertNear(a cross b rotatedBy q, (a rotatedBy q) cross (b rotatedBy q)) // no mirror image
        assertNear(a, a rotatedBy q rotatedBy q.conjugate)
        assertNear(a rotatedBy q, a rotatedBy -q)
    }
}

/** `q * p` is p first, then q. */
@Test
fun aProductIsOneTurnAfterTheOther() {
    val random = Random(3)
    repeat(1000) {
        val p = random.turn()
        val q = random.turn()
        val v = random.vector()
        assertNear(v rotatedBy p rotatedBy q, v rotatedBy q * p)
    }
    val p = 90.0.degrees around x
    val q = 90.0.degrees around y
    assertNear(x, y rotatedBy q * p) // y to z, then z to x
    assertNear(z, y rotatedBy p * q) // y stays, then y to z
}

/** The matrix of Rodrigues: v cos θ + (n × v) sin θ + n (n · v)(1 - cos θ), as rows of numbers and without a quaternion. */
private fun rodrigues(θ: Double, n: Vec3): List<Vec3> {
    val c = cos(θ)
    val s = sin(θ)
    val t = 1.0 - c
    return listOf(
        Vec3(t * n.x * n.x + c, t * n.x * n.y - s * n.z, t * n.x * n.z + s * n.y),
        Vec3(t * n.x * n.y + s * n.z, t * n.y * n.y + c, t * n.y * n.z - s * n.x),
        Vec3(t * n.x * n.z - s * n.y, t * n.y * n.z + s * n.x, t * n.z * n.z + c),
    )
}

@Test
fun aQuaternionTurnsAsTheMatrixDoes() {
    val random = Random(4)
    repeat(1000) {
        val axis = random.vector()
        val θ = random.nextDouble(-7.0, 7.0)
        val v = random.vector()
        val (a, b, c) = rodrigues(θ, axis.unit)
        assertNear(Vec3(a dot v, b dot v, c dot v), v rotatedBy (θ around axis))
    }
}

@Test
fun aroundNoAxisNothingTurns() {
    for (axis in listOf(Vec3.ZERO, -Vec3.ZERO, Vec3(1e-200, 0.0, 0.0))) {
        assertEquals(one, 1.0 around axis)
        assertEquals(x, x rotatedBy (1.0 around axis))
    }
    assertNear(1.0 around x, 1.0 around 1e-6 * x) // short, but an axis
}

@Test
fun slerpGoesEvenly() {
    val a = 20.0.degrees around z
    val b = 100.0.degrees around z
    assertNear(a, a slerp b at 0.0)
    assertNear(60.0.degrees around z, a slerp b at 0.5)
    assertNear(b, a slerp b at 1.0)
    assertNear(40.0.degrees around z, a slerp b at 0.25)

    val random = Random(5)
    repeat(1000) {
        val p = random.turn()
        val q = random.turn()
        val half = p slerp q at 0.5
        assertNear(1.0, half.length)
        assertNear(abs(p dot half), abs(half dot q), 1e-9)
        assertNear(x rotatedBy q, x rotatedBy (p slerp q at 1.0), 1e-9)
        assertNear(half, p slerp half at 1.0, 1e-9)
    }
}

@Test
fun slerpTakesTheShortWayAndNeverDividesByZero() {
    // 350 degrees and 10 degrees are 20 apart, through 0.
    assertNear(x, x rotatedBy ((350.0.degrees around z) slerp (10.0.degrees around z) at 0.5))
    val q = 1.0 around x + y
    assertNear(q, q slerp q at 0.3)
    assertNear(q, q slerp -q at 0.3)
    val near = 1.0 + 1e-9 around x + y
    assertNear(q, q slerp near at 0.5, 1e-8)
    val opposite = (0.0 around z) slerp (180.0.degrees around z) at 0.5
    assertNear(1.0, opposite.length)
}

@Test
fun turnToTakesOneDirectionToAnother() {
    val random = Random(6)
    repeat(1000) {
        val a = random.vector()
        val b = random.vector()
        assertNear(b.unit, a.unit rotatedBy (a turnTo b), 1e-9)
    }
    for (a in listOf(x, y, z, -x)) {
        assertNear(a, a rotatedBy (a turnTo a))
        assertNear(-a, a rotatedBy (a turnTo -a))
    }
}

/** What binds how: arithmetic, then the named functions from left to right, then comparisons. */
@Test
fun precedence() {
    assertEquals((x + y).cross(z), x + y cross z)
    assertEquals((2.0 * x).dot(x + y), 2.0 * x dot x + y)
    assertEquals(x.rotatedBy(k * j), x rotatedBy k * j)
    assertEquals((x cross y).rotatedBy(i), x cross y rotatedBy i)
    assertEquals((1.0 / 2.0).around(x + y), 1.0 / 2.0 around x + y)
    assertEquals(i.slerp(j).at(1.0 - 0.25), i slerp j at 1.0 - 0.25)
    assertTrue(x dot y < x dot x && x dot y == 0.0)
}
