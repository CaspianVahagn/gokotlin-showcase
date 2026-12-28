package render

import space.*
import kotlin.math.tan

/** Where a point is in the picture: x to the right, y down, in pixels. [near] is 1 / distance: it changes evenly along a line of the picture. */
value class Pixel(val x: Double, val y: Double, val near: Double)

/** An eye that looks at the point [lookAt]; [angle] (radians) is what it sees between the upper and the lower edge. */
class Camera(val eye: Vec3, lookAt: Vec3, angle: Double, width: Int, height: Int) {
    private val back = (eye - lookAt).unit
    private val right = (Vec3.UP cross back).unit
    private val up = back cross right
    private val scale = height / 2.0 / tan(angle / 2.0)
    private val middle = Pixel(width / 2.0, height / 2.0, 0.0)

    /** The perspective: what is twice as far away is half as large. Null for points that are not in front of the eye. */
    infix fun project(p: Vec3): Pixel? {
        val seen = p - eye
        val distance = -seen dot back
        if (distance < NEAREST) return null
        return Pixel(middle.x + scale * (seen dot right) / distance, middle.y - scale * (seen dot up) / distance, 1.0 / distance)
    }
}

private const val NEAREST = 0.1
