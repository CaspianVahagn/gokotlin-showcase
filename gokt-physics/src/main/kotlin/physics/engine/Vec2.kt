package physics.engine

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A 2D vector in metres (y points up). A Go struct value: arithmetic on it allocates nothing. */
value class Vec2(val x: Double, val y: Double) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(k: Double) = Vec2(x * k, y * k)
    operator fun unaryMinus() = Vec2(-x, -y)

    infix fun dot(o: Vec2): Double = x * o.x + y * o.y
    infix fun cross(o: Vec2): Double = x * o.y - y * o.x

    /** A quarter turn to the left. */
    val left: Vec2 get() = Vec2(-y, x)
    val length: Double get() = sqrt(x * x + y * y)

    companion object {
        val ZERO = Vec2(0.0, 0.0)
        val UP = Vec2(0.0, 1.0)
    }
}

/** `3 y 4`: the vector (3, 4). */
infix fun Number.y(o: Number): Vec2 = Vec2(toDouble(), o.toDouble())

/** A rotation, kept as cosine and sine. */
value class Rot(val c: Double, val s: Double) {
    fun turn(v: Vec2) = Vec2(c * v.x - s * v.y, s * v.x + c * v.y)

    /** The inverse of [turn]: a world direction in the turned frame. */
    fun unturn(v: Vec2) = Vec2(c * v.x + s * v.y, c * v.y - s * v.x)

    val xAxis: Vec2 get() = Vec2(c, s)
    val yAxis: Vec2 get() = Vec2(-s, c)
}

fun rotation(angle: Double) = Rot(cos(angle), sin(angle))
