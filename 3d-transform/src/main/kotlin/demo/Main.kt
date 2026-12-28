package demo

import space.Vec3
import ui.openWindow
import ui.savePng
import go.flag.float64
import go.flag.parse
import go.flag.string
import go.fmt.fprintln
import go.os.exit
import go.os.stderr

fun main() {
    val screenshot = string("screenshot", "", "write one picture to this PNG file, without a window")
    val windowShot = string("window-shot", "", "open the window, write what the graphics card has drawn after a second to this PNG file, and close")
    val show = string("show", "all", "cube, pyramid, teapot or all")
    val axis = string("axis", "0.4,1,0.2", "the axis of the rotation, x,y,z")
    val angle = float64("angle", 40.0, "the angle in degrees")
    parse()

    val model = Model()
    val numbers = axis!!.split(",").mapNotNull { it.trim().toDoubleOrNull() }
    val shown = Show.entries.find { it.name.lowercase() == show!! }
    if (numbers.size != 3 || shown == null) {
        fprintln(stderr, "3d-transform: -axis takes three numbers, -show one of cube, pyramid, teapot, all")
        exit(2)
        return
    }
    model.show = shown
    model.axis = Vec3(numbers[0], numbers[1], numbers[2])
    model.angle = angle!!
    model.jump()
    val file = screenshot!!
    if (file == "") openWindow(Transform(model), windowShot!!) else savePng(Transform(model), file)
}
