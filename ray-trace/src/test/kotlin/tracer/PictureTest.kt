package tracer

import geometry.*
import kotlin.test.*
import go.runtime.gomaxprocs

private val camera = Camera(eye = Vec3(0.0, 1.5, 6.0), lookAt = Vec3(0.0, 0.8, 0.0), angle = 40.0)
private val lamp = Lamp(squarePanel(Vec3(-3.0, 5.0, 2.0), facing = Vec3.ZERO, side = 1.5), gray(40.0))

private val scene = World(
    listOf(
        Plane(Vec3.UP, 0.0) of Checkerboard(Material(gray(0.8)), Material(gray(0.1))),
        cube(Vec3(-1.5, 0.0, 0.0), 1.0, yaw = 0.4) of (metal(0.9, 0.5, 0.3) rough 0.0),
        Sphere(Vec3(0.0, 0.7, 0.0), 0.7) of (metal(0.9, 0.9, 0.9) rough 0.2),
        pyramid(Vec3(1.5, 0.0, 0.0), 1.0, 1.2, yaw = 0.2) of Material(Color(0.8, 0.2, 0.1)),
    ),
    lamp, Sky(gray(0.5), Color(0.1, 0.2, 0.5)),
)

/** The same picture from one core, from all cores, and pixel by pixel from the last one to the first. */
@Test
fun aPictureDoesNotDependOnTheGoroutines() {
    val size = 64 x 36
    val picture = scene.render(camera, size, 2)
    val before = gomaxprocs(1)
    val alone = scene.render(camera, size, 2)
    gomaxprocs(before)
    for (y in size.height - 1 downTo 0) for (x in size.width - 1 downTo 0) {
        assertEquals(picture[x, y], alone[x, y])
        assertEquals(picture[x, y], scene.pixel(camera, size, 2, x, y))
        val c = picture[x, y]
        assertTrue(c.r >= 0.0 && c.g >= 0.0 && c.b >= 0.0 && c.luminance < 100.0, "pixel $x $y is $c") // and no NaN
    }
}

/** A perfect mirror that loses nothing, in a sky of one colour, cannot be seen. */
@Test
fun aWhiteMirrorInWhiteLightDisappears() {
    val mirror = metal(1.0, 1.0, 1.0) rough 0.0
    val whiteLamp = Lamp(lamp.panel, Color.WHITE)
    for (shape in listOf(Sphere(Vec3.UP, 0.8), cube(Vec3.ZERO, 1.0, yaw = 0.3), pyramid(Vec3.ZERO, 1.0, 1.5))) {
        val picture = World(listOf(shape of mirror), whiteLamp, Sky(Color.WHITE, Color.WHITE)).render(camera, 32 x 18, 1)
        for (y in 0..<18) for (x in 0..<32) assertTrue((picture[x, y] - Color.WHITE).luminance in -1e-9..1e-9, "pixel $x $y is ${picture[x, y]}")
    }
}

/** The light of a lamp on chalk, against the solid angle formula. */
@Test
fun theLampIsAsBrightAsItShouldBe() {
    val chalk = Material(gray(0.5)) rough 1.0
    val top = Lamp(squarePanel(center = 10.0 * Vec3.UP, facing = Vec3.ZERO, side = 1.0), gray(1000.0))
    val world = World(listOf(Plane(Vec3.UP, 0.0) of chalk), top, Sky(Color.BLACK, Color.BLACK))
    val rng = Rng(5)
    var sum = Color.BLACK
    repeat(100_000) { sum += world.light(Vec3(0.0, 1.0, 1.0) towards Vec3(0.0, -1.0, -1.0), rng) }
    val light = Surface(Vec3.UP, Vec3(0.0, 1.0, 1.0).unit, chalk) towards Vec3.UP
    val expected = 1000.0 * light.density * light.filter.r / 100.0 // area 1 at distance 10
    assertTrue(sum.r / 100_000 / expected in 0.98..1.02, "${sum.r / 100_000} instead of $expected")
}

@Test
fun infixBuildsTheScene() {
    val rough = metal(0.9, 0.5, 0.3) rough 0.25
    assertEquals(0.25, rough.roughness)
    assertTrue(rough.metal)
    assertEquals(Size(64, 36), 64 x 64 * 9 / 16)
    val sky = Color.BLACK to Color.WHITE mix 0.25
    assertEquals(gray(0.25), sky)
    val board = Checkerboard(rough, rough rough 0.5, size = 2.0)
    assertEquals(0.25, (board at Vec3(0.1, 0.0, 0.1)).roughness)
    assertEquals(0.5, (board at Vec3(-0.1, 0.0, 0.1)).roughness)
    assertEquals(0.5, (board at Vec3(0.1, 0.0, 2.1)).roughness)
    assertEquals(0.25, (board at Vec3(-0.1, 0.0, -0.1)).roughness)
}
