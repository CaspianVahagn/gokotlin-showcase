package demo

import space.*
import ui.Area
import ui.Point
import ui.Slider
import kotlin.test.*

private fun Quaternion.isRotation() = length in 1.0 - 1e-9..1.0 + 1e-9

@Test
fun theSlidersTurnTheObject() {
    val screen = Transform(Model())
    screen.model.turning = false
    fun drag(row: Int, x: Double) {
        screen.press(Point(150.0, 180.0 + row * 52.0))
        screen.move(Point(x, 900.0)) // the mouse may leave the slider while it is held
        screen.release()
        screen.move(Point(150.0, 180.0)) // released: nothing moves any more
    }
    drag(0, 1000.0)
    drag(1, 148.0)
    drag(2, -50.0)
    assertEquals(Vec3(1.0, 0.0, -1.0), screen.model.axis)
    drag(3, 86.0)
    assertEquals(90.0, screen.model.angle)
    assertEquals(90.0.degrees around Vec3(1.0, 0.0, -1.0), screen.model.wanted)
}

@Test
fun theAngleSliderStopsTheTurning() {
    val screen = Transform(Model())
    assertTrue(screen.model.turning)
    screen.press(Point(200.0, 336.0))
    assertFalse(screen.model.turning)
}

@Test
fun aSliderSnapsToItsMiddleAndEnds() {
    val slider = Slider("", Area(0.0, 0.0, 216.0, 40.0), -1.0, 1.0, 0, { 0.0 }, {}, { "" })
    assertEquals(-1.0, slider.valueAt(-5.0))
    assertEquals(-1.0, slider.valueAt(8.0))
    assertEquals(0.0, slider.valueAt(111.0))
    assertEquals(0.5, slider.valueAt(158.0))
    assertEquals(1.0, slider.valueAt(400.0))
}

@Test
fun withoutAnAxisThereIsNoNaN() {
    val model = Model()
    for (axis in listOf(Vec3.UP, Vec3.ZERO, Vec3(0.0, 0.0, -0.0), -Vec3.UP, Vec3(1e-300, 0.0, 0.0), Vec3.RIGHT)) {
        model.axis = axis
        repeat(30) {
            model.tick(0.016)
            assertTrue(model.shown.isRotation(), "$axis ${model.shown}")
        }
        for (body in model.bodies()) assertTrue(body.turn.isRotation(), "$axis ${body.turn}")
    }
}

@Test
fun theShownRotationComesToRestAtTheWantedOne() {
    val model = Model()
    model.turning = false
    model.axis = Vec3.RIGHT
    model.angle = 300.0
    repeat(300) { model.tick(0.016) }
    val v = Vec3(1.0, 2.0, 3.0)
    assertTrue(((v rotatedBy model.shown) - (v rotatedBy (300.0.degrees around Vec3.RIGHT))).length < 1e-9)
}

@Test
fun afterAFullTurnItGoesOn() {
    val model = Model()
    model.angle = 359.9
    model.jump()
    val before = Vec3.RIGHT rotatedBy model.shown
    model.tick(0.016)
    assertTrue(model.angle < 1.0)
    assertTrue(((Vec3.RIGHT rotatedBy model.shown) - before).length < 0.02, "no jump")
}
