package physics.sim

import physics.engine.Shape
import physics.engine.Vec2
import physics.world.Role

/** What the UI may ask of the simulation. */
sealed interface Command

/** Fires at [angle] (radians, counterclockwise from the x axis) with [charge] of the way from the lowest to the highest speed. */
data class Fire(val angle: Double, val charge: Double) : Command

data object NextLevel : Command
data object Restart : Command

/** One piece as it was after a tick. A struct value: a snapshot is one block of memory. */
value class PieceView(
    val id: Int,
    val role: Role,
    val shape: Shape,
    val color: Int,
    val pos: Vec2,
    val angle: Double,
    val lastPos: Vec2,
    val lastAngle: Double,
    val glow: Double,
    val asleep: Boolean,
) {
    /** The position at [t] (0 to 1) of the way from the last tick to this one. */
    fun posAt(t: Double): Vec2 = lastPos + (pos - lastPos) * t
    fun angleAt(t: Double): Double = lastAngle + (angle - lastAngle) * t
}

/** A place where two pieces hit each other hard. */
value class Hit(val at: Vec2, val speed: Double)

/** The world after one tick. Nothing in it changes afterwards, so any goroutine may read it. */
class Snapshot(
    val tick: Int,

    /** When the world is in this state, in seconds of the simulation's clock. The ticks are evenly spaced in it, whenever they were computed. */
    val at: Double,
    val pieces: List<PieceView>,
    val level: String,
    val levelNumber: Int,
    val score: Int,
    val shots: Int,
    val standing: Int,
    val cleared: Boolean,
    val awake: Boolean,
    /** How long the tick took. */
    val tickMicros: Double,
)
