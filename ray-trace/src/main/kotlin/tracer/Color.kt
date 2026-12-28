package tracer

import kotlin.math.pow

/** Light: red, green and blue, linear and without an upper limit. */
value class Color(val r: Double, val g: Double, val b: Double) {
    operator fun plus(o: Color) = Color(r + o.r, g + o.g, b + o.b)
    operator fun minus(o: Color) = Color(r - o.r, g - o.g, b - o.b)

    /** Light through a filter, or off a coloured surface. */
    operator fun times(o: Color) = Color(r * o.r, g * o.g, b * o.b)
    operator fun times(k: Double) = Color(r * k, g * k, b * k)
    operator fun div(k: Double) = Color(r / k, g / k, b / k)

    /** How bright the eye finds it. */
    val luminance: Double get() = 0.2126 * r + 0.7152 * g + 0.0722 * b

    fun map(f: (Double) -> Double) = Color(f(r), f(g), f(b))

    companion object {
        val BLACK = Color(0.0, 0.0, 0.0)
        val WHITE = Color(1.0, 1.0, 1.0)
    }
}

operator fun Double.times(c: Color): Color = c * this

fun gray(v: Double) = Color(v, v, v)

/** `(a to b) mix t`: a for t = 0, b for t = 1. */
infix fun Pair<Color, Color>.mix(t: Double): Color = (1.0 - t) * first + t * second

/** The filmic curve of Narkowicz (ACES): endless light to 0..1, bright parts fade to white. */
fun filmic(x: Double): Double = (x * (2.51 * x + 0.03) / (x * (2.43 * x + 0.59) + 0.14)).coerceIn(0.0, 1.0)

/** The transfer curve of sRGB: linear light to the numbers in a PNG. */
fun gamma(x: Double): Double = if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055
