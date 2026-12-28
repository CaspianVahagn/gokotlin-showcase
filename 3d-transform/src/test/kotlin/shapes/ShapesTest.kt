package shapes

import space.*
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.test.*

private fun near(a: Vec3, b: Vec3, tolerance: Double = 1e-9) = (a - b).length <= tolerance

private fun assertNear(expected: Vec3, actual: Vec3, tolerance: Double = 1e-9) =
    assertTrue(near(expected, actual, tolerance), "expected $expected but was $actual")

@Test
fun aCurveEndsAtItsEndsAndStartsTowardsItsSecondPoint() {
    val curve = listOf(Vec3(0.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(1.0, 1.0, 2.0), Vec3(1.0, 0.0, 0.0))
    assertEquals(curve.first(), curve bezier 0.0)
    assertEquals(curve.last(), curve bezier 1.0)
    assertNear(Vec3(0.5, 0.75, 0.75), curve bezier 0.5) // (a + 3b + 3c + d) / 8
    assertNear(3.0 * (curve[1] - curve[0]), curve.derivative bezier 0.0)
    assertNear(((curve bezier 0.3 + 1e-6) - (curve bezier 0.3 - 1e-6)) / 2e-6, curve.derivative bezier 0.3, 1e-6)
}

@Test
fun aPatchGoesThroughItsCorners() {
    val patches = teapotParts.values.flatten()
    assertEquals(32, patches.size)
    for (patch in patches) {
        assertEquals(4, patch.rows.size)
        assertNear(patch.rows[0][0], patch.point(0.0, 0.0))
        assertNear(patch.rows[0][3], patch.point(0.0, 1.0))
        assertNear(patch.rows[3][0], patch.point(1.0, 0.0))
        assertNear(patch.rows[3][3], patch.point(1.0, 1.0))
    }
}

/** The four edges of a patch, each by its control points: two patches with the same ones meet without a gap. */
private fun Patch.edges() = listOf(rows.first(), rows.last(), rows.map { it.first() }, rows.map { it.last() })

private fun same(a: List<Vec3>, b: List<Vec3>) = a.indices.all { near(a[it], b[it]) }

/** Closed everywhere but where Newell left it open: around the lid, at the tip of the spout, and where spout and handle end inside the body. */
@Test
fun theTeapotIsClosedWhereItShouldBe() {
    val open = mutableMapOf<String, Int>()
    var points = 0
    for ((name, patches) in teapotParts) {
        val others = teapotParts.values.flatten()
        for (patch in patches) for (edge in patch.edges()) {
            if (edge.all { near(it, edge[0]) }) {
                points++ // the middle of the lid and of the bottom
                continue
            }
            val meeting = others.sumOf { other -> other.edges().count { same(edge, it) || same(edge, it.reversed()) } }
            assertTrue(meeting in 1..2, "$meeting patches of $name share an edge")
            if (meeting == 1) open[name] = (open[name] ?: 0) + 1
        }
    }
    assertEquals(8, points)
    assertEquals(4, open["lid"])
    assertEquals(4, open["rim"])
    assertNull(open["body"])
    assertNull(open["bottom"])
    assertEquals(4, open["handle"])
    assertEquals(4, open["spout"])
}

@Test
fun thePartsAreWhereTheyBelong() {
    fun points(name: String) = teapotParts.getValue(name).flatMap { patch ->
        List(11) { u -> List(11) { v -> patch.point(u / 10.0, v / 10.0) } }.flatten()
    }
    val all = teapotParts.keys.flatMap { points(it) }
    assertTrue(abs(all.minOf { it.y }) < 1e-9 && abs(all.maxOf { it.y } - 3.15) < 1e-9, "it stands on 0 and is 3.15 high")
    assertTrue(all.maxOf { it.z } in 1.99..2.01 && all.minOf { it.z } in -2.01..-1.99, "the belly is 4 wide")

    assertTrue(points("lid").all { it.y >= 2.4 - 1e-9 && hypot(it.x, it.z) < 1.31 }, "the lid is on top")
    assertTrue(points("rim").minOf { hypot(it.x, it.z) } > points("lid").maxOf { hypot(it.x, it.z) }, "and fits inside the rim")
    assertTrue(points("spout").all { it.x >= 1.7 - 1e-9 } && points("spout").maxOf { it.x } > 3.2, "the spout is on the right")
    assertTrue(points("handle").all { it.x <= -1.5 + 1e-9 } && points("handle").minOf { it.x } < -2.8, "the handle on the left")
    // Spout and handle begin inside of the body.
    fun belly(height: Double) = points("body").filter { abs(it.y - height) < 0.12 }.maxOf { hypot(it.x, it.z) }
    for (y in listOf(0.6, 1.425)) assertTrue(1.7 < belly(y), "the spout at $y")
    for ((x, y) in listOf(1.6 to 2.025, 1.5 to 2.25)) assertTrue(x < belly(y), "the handle at $y")
}

@Test
fun normalsPointOutwards() {
    for (mesh in listOf(cube(2.0), pyramid(2.0, 2.0))) {
        assertTrue(mesh.solid)
        for (v in mesh.vertices) assertTrue(v.at dot v.normal > 0.0, "$v")
    }
    for (name in listOf("rim", "body")) for (patch in teapotParts.getValue(name)) {
        val v = patch.vertex(0.9, 0.4)
        assertTrue(v.at.x * v.normal.x + v.at.z * v.normal.z > 0.0, "$name $v")
    }
    for (patch in teapotParts.getValue("lid")) assertTrue(patch.normal(0.1, 0.5).y != 0.0)
    assertNear(Vec3.UP, teapotParts.getValue("lid")[0].normal(0.0, 0.5), 1e-2)
    assertNear(-Vec3.UP, teapotParts.getValue("bottom")[0].normal(1.0, 0.5), 1e-2)
    // The back of the tubes looks back, the front looks to the eye.
    for (name in listOf("handle", "spout")) for ((n, patch) in teapotParts.getValue(name).withIndex()) {
        val normal = patch.normal(0.5, 0.5)
        assertTrue(if (n % 2 == 0) normal.z < 0.0 else normal.z > 0.0, "$name $n $normal")
    }
}

/** The order of the corners of a triangle and the normals of its corners tell the same outside. */
@Test
fun trianglesAndNormalsAgree() {
    for (mesh in listOf(cube(1.0), pyramid(1.0, 2.0), arrow(1.0, 0.05, rgb(0xFFFFFF)), teapot(2.0))) {
        for (t in mesh.triangles) {
            val (a, b, c) = listOf(t.a, t.b, t.c).map { mesh.vertices[it] }
            val area = b.at - a.at cross c.at - a.at
            if (area.length < 1e-7) continue // at the middle of the lid and of the bottom
            assertTrue(area dot a.normal + b.normal + c.normal > 0.0, "$a $b $c")
        }
        for (v in mesh.vertices) assertTrue(abs(v.normal.length - 1.0) < 1e-9, "$v")
    }
}

@Test
fun cubeAndPyramidHaveTheirSizes() {
    val cube = cube(2.0)
    assertEquals(12, cube.triangles.size)
    for (v in cube.vertices) assertTrue(abs(v.at.length - sqrt(3.0)) < 1e-12)
    val pyramid = pyramid(2.0, 3.0)
    assertEquals(6, pyramid.triangles.size)
    assertEquals(1.5, pyramid.vertices.maxOf { it.at.y })
    assertEquals(-1.5, pyramid.vertices.minOf { it.at.y })
}
