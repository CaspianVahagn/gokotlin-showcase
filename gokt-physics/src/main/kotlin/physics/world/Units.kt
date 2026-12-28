package physics.world

/*
 * Units, so that a world reads as it is meant: `bounds(-20.m..40.m, -10.m..30.m)`, `speed = 8.mps..34.mps`,
 * `wood box 1.m x 0.5.m`. Every unit is a named float64 in Go.
 */

value class Meters(val v: Double) {
    operator fun unaryMinus() = Meters(-v)
    operator fun plus(o: Meters) = Meters(v + o.v)
    operator fun times(k: Number) = Meters(v * k.toDouble())
    operator fun rangeTo(o: Meters) = Span(v, o.v)
    infix fun x(height: Meters) = Size(v, height.v)
}

value class Speed(val v: Double) {
    operator fun rangeTo(o: Speed) = Span(v, o.v)
}

/** From one value to another: what `a..b` gives for two values of a unit. */
value class Span(val from: Double, val to: Double) {
    /** The value at [t] of the way, 0 to 1. */
    fun at(t: Double): Double = from + (to - from) * t
}

value class Size(val width: Double, val height: Double)

val Number.m: Meters get() = Meters(toDouble())
val Number.mps: Speed get() = Speed(toDouble())
