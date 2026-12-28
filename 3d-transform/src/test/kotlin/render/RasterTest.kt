package render

import shapes.*
import space.*
import kotlin.math.abs
import kotlin.test.*

private val red = rgb(0xFF0000)
private val blue = rgb(0x0000FF)
private val paper = rgb(0x000000)

private fun Raster.channel(x: Int, y: Int, n: Int) = picture.bytes[4 * (y * width + x) + n].toInt() and 0xFF

/** A square of 2 x 2 at depth [z] that looks to the eye. */
private fun card(z: Double, color: Color) = mesh(solid = true) {
    flat(color, Vec3(-1.0, -1.0, z), Vec3(1.0, -1.0, z), Vec3(1.0, 1.0, z), Vec3(-1.0, 1.0, z))
}

@Test
fun theCameraMakesFarThingsSmall() {
    val camera = Camera(eye = Vec3(0.0, 0.0, 10.0), lookAt = Vec3.ZERO, angle = 90.0.degrees, width = 200, height = 100)
    assertEquals(Pixel(100.0, 50.0, 0.1), camera project Vec3.ZERO)
    // 90 degrees: at distance 10 the upper edge is 10 up.
    val top = (camera project Vec3(0.0, 10.0, 0.0))!!
    assertTrue(abs(top.x - 100.0) < 1e-9 && abs(top.y) < 1e-9)
    val near = (camera project Vec3(1.0, 0.0, 5.0))!!
    val far = (camera project Vec3(1.0, 0.0, -10.0))!!
    assertTrue(abs((near.x - 100.0) - 4.0 * (far.x - 100.0)) < 1e-9, "four times as far, a quarter of the size")
    assertNull(camera project Vec3(0.0, 0.0, 10.0), "in the eye")
    assertNull(camera project Vec3(0.0, 0.0, 11.0), "behind it")
}

/** The nearer one wins, whichever is drawn first. */
@Test
fun depthDecidesNotTheOrder() {
    val raster = Raster(60, 40, paper)
    val front = card(1.0, red) turnedBy Quaternion.ONE
    val back = card(-1.0, blue) turnedBy Quaternion.ONE
    for (bodies in listOf(listOf(front, back), listOf(back, front))) {
        raster.draw(bodies)
        assertTrue(raster.channel(30, 20, 0) > 80 && raster.channel(30, 20, 2) < raster.channel(30, 20, 0), "red is in front")
    }
    raster.draw(listOf(front turnedTo 180.0, back)) // the red card shows its back, which a solid body does not have
    assertTrue(raster.channel(30, 20, 2) > 80 && raster.channel(30, 20, 0) < raster.channel(30, 20, 2), "blue is seen")
}

private infix fun Body.turnedTo(angle: Double) = mesh turnedBy (angle.degrees around Vec3.UP) movedTo place

/** Two cards through each other: no order of whole cards is right, each is in front on one side. */
@Test
fun surfacesMayCutEachOther() {
    fun sheet(color: Color) = Mesh(card(0.0, color).vertices, card(0.0, color).triangles, solid = false)
    val raster = Raster(60, 40, paper)
    raster.draw(listOf(sheet(red) turnedBy (45.0.degrees around Vec3.UP), sheet(blue) turnedBy (-45.0.degrees around Vec3.UP)))
    val left = raster.channel(25, 20, 0) > raster.channel(25, 20, 2)
    val right = raster.channel(35, 20, 0) > raster.channel(35, 20, 2)
    assertTrue(left && !right, "turned to the right, the left side of the red card comes forward")
}

@Test
fun aPictureIsTheSameEveryTime() {
    val q = 1.0 around Vec3(1.0, 2.0, 0.5)
    val bodies = listOf(teapot(2.0, steps = 5) turnedBy q, cube(1.0) turnedBy q movedTo Vec3.RIGHT)
    val a = Raster(80, 60, paper).also { it.draw(bodies) }
    val b = Raster(80, 60, paper)
    b.draw(listOf(cube(3.0) turnedBy q)) // nothing of the last picture stays
    b.draw(bodies)
    assertTrue(a.picture.bytes.contentEquals(b.picture.bytes))
    assertEquals(2, b.picture.version)
    assertTrue(a.picture.bytes.any { it.toInt() != 0 && it.toInt() != -1 })
}
