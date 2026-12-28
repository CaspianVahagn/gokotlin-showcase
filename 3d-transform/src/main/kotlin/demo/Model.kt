package demo

import render.*
import shapes.*
import space.*
import kotlin.math.exp

enum class Show(val title: String) { CUBE("Cube"), PYRAMID("Pyramid"), TEAPOT("Teapot"), ALL("All") }

/** What the sliders set, and the rotation that is shown. */
class Model {
    var show = Show.ALL
    var axis = Vec3(0.4, 1.0, 0.2)

    /** In degrees. */
    var angle = 40.0
    var turning = true

    val wanted: Quaternion get() = angle.degrees around axis

    /** Follows [wanted] smoothly, also when an axis jumps. */
    var shown: Quaternion = wanted
        private set

    /** [seconds] later. */
    fun tick(seconds: Double) {
        if (turning) angle = (angle + SPEED * seconds) % 360.0
        shown = shown slerp wanted at 1.0 - exp(-12.0 * seconds)
    }

    fun jump() { shown = wanted }

    /** The objects with the axis of the rotation and their own x, y and z axes. */
    fun bodies(): List<Body> = when (show) {
        Show.CUBE -> placed(cube, Vec3.ZERO)
        Show.PYRAMID -> placed(pyramid, Vec3.ZERO)
        Show.TEAPOT -> placed(teapot, Vec3.ZERO)
        Show.ALL -> placed(smallCube, -2.05 * Vec3.RIGHT + 0.95 * Vec3.UP) + placed(smallPyramid, 2.05 * Vec3.RIGHT + 0.95 * Vec3.UP) +
            placed(smallTeapot, -1.0 * Vec3.UP)
    }

    private fun placed(thing: Thing, place: Vec3): List<Body> {
        val parts = mutableListOf(thing.mesh turnedBy shown movedTo place)
        for ((arrow, direction) in thing.axes) parts += arrow turnedBy shown * (Vec3.FRONT turnTo direction) movedTo place
        if (axis.length > 1e-3) parts += thing.axis turnedBy (Vec3.FRONT turnTo axis) movedTo place
        return parts
    }
}

/** A mesh with arrows that are a little longer than it is. */
private class Thing(val mesh: Mesh, size: Double) {
    val axis = arrow(1.1 * size, 0.022 * size, rgb(0xF2F4F8))
    val axes = listOf(arrow(size, 0.016 * size, rgb(0xE5484D)) to Vec3.RIGHT, arrow(size, 0.016 * size, rgb(0x46A758)) to Vec3.UP, arrow(size, 0.016 * size, rgb(0x3E8BFF)) to Vec3.FRONT)
}

private val cube = Thing(cube(2.1), 1.65)
private val pyramid = Thing(pyramid(2.4, 2.4), 1.7)
private val teapot = Thing(teapot(2.1, steps = 16), 2.35)
private val smallCube = Thing(cube(1.15), 0.95)
private val smallPyramid = Thing(pyramid(1.35, 1.35), 1.0)
private val smallTeapot = Thing(teapot(1.2), 1.35)

private const val SPEED = 30.0 // degrees per second
