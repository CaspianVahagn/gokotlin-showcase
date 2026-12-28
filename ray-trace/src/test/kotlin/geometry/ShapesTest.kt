package geometry

import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.*

private val origin = Vec3.ZERO

private fun assertHit(shape: Shape, ray: Ray, t: Double, normal: Vec3) {
    val hit = shape hitBy ray
    assertNotNull(hit)
    assertNear(t, hit.t)
    assertNear(normal, hit.normal)
}

@Test
fun aSphereIsHitInFront() {
    val sphere = Sphere(Vec3(0.0, 0.0, -5.0), 2.0)
    assertHit(sphere, origin towards -Vec3.FRONT, 3.0, Vec3.FRONT)
    assertHit(sphere, Vec3(0.0, 9.0, -5.0) towards -Vec3.UP, 7.0, Vec3.UP)
    assertNull(sphere hitBy (origin towards Vec3.FRONT), "behind the ray")
    assertNull(sphere hitBy (Vec3(2.1, 0.0, 0.0) towards -Vec3.FRONT), "beside it")
    assertNull(sphere hitBy (sphere.center towards Vec3.UP), "a hit is from outside")
}

@Test
fun aPlaneIsHitFromAbove() {
    val floor = Vec3(0.0, 3.0, 0.0) through Vec3(8.0, 1.0, 9.0)
    assertEquals(Plane(Vec3.UP, 1.0), floor)
    assertHit(floor, Vec3(0.0, 3.0, 0.0) towards Vec3(1.0, -1.0, 0.0), 2.0 * sqrt(2.0), Vec3.UP)
    assertNull(floor hitBy (Vec3(0.0, 3.0, 0.0) towards Vec3.UP), "above and away")
    assertNull(floor hitBy (Vec3(0.0, 3.0, 0.0) towards Vec3.RIGHT), "beside it")
    assertNull(floor hitBy (origin towards Vec3.UP), "from below")
}

@Test
fun aCubeIsHitOnEveryFace() {
    val cube = cube(-Vec3.UP, side = 2.0)
    for (n in listOf(Vec3.RIGHT, Vec3.UP, Vec3.FRONT).flatMap { listOf(it, -it) }) {
        assertHit(cube, 5.0 * n towards -n, 4.0, n)
        assertNull(cube hitBy (5.0 * n towards n), "away from it")
    }
    assertNull(cube hitBy (Vec3(5.0, 1.1, 0.0) towards -Vec3.RIGHT), "above it")
    assertNull(cube hitBy (origin towards Vec3.UP), "from inside")
}

@Test
fun aTurnedCubeShowsItsEdge() {
    val cube = cube(-Vec3.UP, side = 2.0, yaw = kotlin.math.PI / 4)
    val hit = cube hitBy (Vec3(5.0, 0.0, 0.01) towards -Vec3.RIGHT)
    assertNotNull(hit)
    assertNear(5.0 - sqrt(2.0) + 0.01, hit.t)
    assertNear(Vec3(1.0, 0.0, 1.0).unit, hit.normal)
}

/** Möller and Trumbore: the distance to the triangle a b c, seen from the side from which it runs against the clock. */
private fun triangle(ray: Ray, a: Vec3, b: Vec3, c: Vec3): Double? {
    val p = ray.direction cross c - a
    val det = b - a dot p
    if (det <= 0.0) return null
    val s = ray.origin - a
    val u = s dot p
    val q = s cross b - a
    val v = ray.direction dot q
    return if (u >= 0.0 && v >= 0.0 && u + v <= det) (c - a dot q) / det else null
}

/** The pyramid of planes against the same body made of triangles, with another algorithm. */
@Test
fun aPyramidIsItsTriangles() {
    val pyramid = pyramid(origin, side = 2.0, height = 3.0, yaw = 0.3)
    val apex = 3.0 * Vec3.UP
    val corners = listOf(Vec3(1.0, 0.0, 1.0), Vec3(1.0, 0.0, -1.0), Vec3(-1.0, 0.0, -1.0), Vec3(-1.0, 0.0, 1.0)).map { it turnedBy 0.3 }
    val triangles = corners.indices.map { Triple(corners[it], corners[(it + 1) % 4], apex) } +
        listOf(Triple(corners[0], corners[2], corners[1]), Triple(corners[0], corners[3], corners[2]))

    val random = Random(4)
    var hits = 0
    repeat(20_000) {
        val from = Vec3(0.0, 1.0, 0.0) + 6.0 * random.direction()
        val ray = from towards Vec3(0.0, 1.0, 0.0) + 1.5 * random.direction() - from
        val expected = triangles.mapNotNull { (a, b, c) -> triangle(ray, a, b, c) }.filter { it > 0.0 }.minOrNull()
        val hit = pyramid hitBy ray
        assertEquals(expected == null, hit == null, "$ray")
        if (expected != null && hit != null) {
            hits++
            assertNear(expected, hit.t)
            assertTrue(ray.direction dot hit.normal < 0.0, "the normal looks at the ray")
        }
    }
    assertTrue(hits in 5_000..19_000, "$hits hits")
}

@Test
fun aPanelHasOneSideAndFourEdges() {
    val panel = squarePanel(center = 4.0 * Vec3.UP, facing = origin, side = 2.0)
    assertNear(-Vec3.UP, panel.normal)
    assertNear(4.0, panel.area)
    assertHit(panel, Vec3(0.9, 0.0, -0.9) towards Vec3.UP, 4.0, -Vec3.UP)
    assertNull(panel hitBy (Vec3(1.1, 0.0, 0.0) towards Vec3.UP), "beside it")
    assertNull(panel hitBy (5.0 * Vec3.UP towards -Vec3.UP), "from behind")
    assertNear(4.0 * Vec3.UP, panel.point(0.5, 0.5))
}
