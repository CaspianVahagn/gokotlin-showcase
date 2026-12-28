package tracer

import geometry.*
import kotlin.math.PI
import kotlin.math.tan

/** An eye that looks at a point; [angle] is what it sees from the left to the right edge, in degrees. */
class Camera(val eye: Vec3, lookAt: Vec3, angle: Double) {
    private val forward = (lookAt - eye).unit
    private val right = (forward cross Vec3.UP).unit
    private val up = right cross forward
    private val reach = tan(angle * PI / 360)

    /** The ray through a point of the picture: x from -1 (left) to 1 (right), y upwards in the same unit. */
    fun through(x: Double, y: Double): Ray = eye towards forward + reach * (x * right + y * up)
}
