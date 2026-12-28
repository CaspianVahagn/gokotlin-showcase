package tracer

import geometry.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.*

private fun assertNear(expected: Double, actual: Double, tolerance: Double, what: String = "") =
    assertTrue(abs(expected - actual) <= tolerance, "$what expected $expected but was $actual")

private val view = Vec3(0.6, 0.8, 0.0)
private const val TRIES = 200_000

@Test
fun aPerfectMirrorHasOneDirection() {
    val bounce = Surface(Vec3.UP, view, metal(0.9, 0.5, 0.1) rough 0.0).bounce(Rng(1))
    assertNotNull(bounce)
    assertTrue(bounce.density.isInfinite())
    assertNear(0.0, (bounce.direction - Vec3(-0.6, 0.8, 0.0)).length, 1e-12)
    assertNear(0.9 + 0.1 * 0.2 * 0.2 * 0.2 * 0.2 * 0.2, bounce.filter.r, 1e-12)
}

/**
 * [Surface.bounce] draws directions at random, [Surface.towards] says how likely each one is. Both have to tell the same:
 * the integral over the hemisphere, from evenly spread directions, against the average of the bounces.
 */
@Test
fun bouncesFollowTheirDensity() {
    val materials = listOf(Material(gray(0.8)) rough 1.0, Material(Color(0.2, 0.5, 0.9)) rough 0.4, metal(1.0, 0.8, 0.3) rough 0.6, metal(1.0, 1.0, 1.0) rough 1.0)
    for (material in materials) {
        val surface = Surface(Vec3.UP, view, material)
        val rng = Rng(7)
        var kept = 0
        var bounced = Color.BLACK
        var chance = 0.0
        var spread = Color.BLACK
        repeat(TRIES) {
            surface.bounce(rng)?.let {
                kept++
                bounced += it.filter
            }
            val y = rng.next()
            val turn = 2.0 * PI * rng.next()
            val r = sqrt(1.0 - y * y)
            val b = surface towards Vec3(r * kotlin.math.cos(turn), y, r * kotlin.math.sin(turn))
            chance += 2.0 * PI * b.density
            spread += 2.0 * PI * b.density * b.filter
        }
        assertNear(kept.toDouble() / TRIES, chance / TRIES, 0.02, "chance of $material")
        assertNear(bounced.r / TRIES, spread.r / TRIES, 0.02, "red of $material")
        assertNear(bounced.b / TRIES, spread.b / TRIES, 0.02, "blue of $material")
        assertTrue(bounced.r / TRIES < 1.0 + 1e-9, "no surface makes light: $material")
    }
}

@Test
fun nothingGoesBelowTheSurface() {
    val bounce = Surface(Vec3.UP, view, Material(gray(0.8))) towards Vec3(0.6, -0.8, 0.0)
    assertEquals(0.0, bounce.density)
    assertEquals(Color.BLACK, bounce.filter)
}

@Test
fun trustAddsUpToOne() {
    assertEquals(1.0, (3.0 trust 5.0) + (5.0 trust 3.0))
    assertEquals(1.0, Double.POSITIVE_INFINITY trust 5.0)
    assertTrue(100.0 trust 1.0 > 0.99)
}

@Test
fun fresnelGoesToWhite() {
    val copper = Color(0.9, 0.5, 0.3)
    assertEquals(copper, fresnel(copper, 1.0))
    assertEquals(Color.WHITE, fresnel(copper, 0.0))
}

@Test
fun theRandomNumbersAreEven() {
    val rng = Rng(42)
    val tenths = IntArray(10)
    repeat(100_000) { tenths[(rng.next() * 10.0).toInt()]++ }
    for (n in tenths) assertTrue(n in 9_600..10_400, "$n of 10000")
}
