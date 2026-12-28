package physics.world

import physics.engine.Body
import physics.engine.Box
import physics.engine.Circle
import physics.engine.Shape
import physics.engine.Surface
import physics.engine.Vec2

@DslMarker
annotation class WorldDsl

/** What a piece is made of; [color] is 0xRRGGBB. */
@WorldDsl
class Material {
    /** Mass per square metre. */
    var density: Double = 1.0
    var friction: Double = 0.5

    /** The share of the speed that an impact keeps, 0 to 1. */
    var bounce: Double = 0.0
    var color: Int = 0x999999

    fun surface() = Surface(density, friction, bounce)
}

/** A shape made of a material, not placed yet. */
class Brick(val material: Material, val shape: Shape) {
    val width: Double
        get() = when (shape) {
            is Box -> shape.hw * 2.0
            is Circle -> shape.radius * 2.0
        }
    val height: Double
        get() = when (shape) {
            is Box -> shape.hh * 2.0
            is Circle -> shape.radius * 2.0
        }
}

/** `wood box 1.m` is a square, `wood box 1.m x 0.5.m` a rectangle. */
infix fun Material.box(width: Meters) = Brick(this, Box(width.v / 2.0, width.v / 2.0))

infix fun Brick.x(height: Meters) = Brick(material, Box(width / 2.0, height.v / 2.0))

infix fun Material.ball(radius: Meters) = Brick(this, Circle(radius.v))

enum class Role { SCENERY, TARGET, BALL }

/** A brick with its place in the world: what the game knows about a [Body] of the engine (its `tag`). */
class Piece(val role: Role, val brick: Brick, at: Vec2) {
    val body: Body = Body(brick.shape, at, surface = brick.material.surface(), fixed = role == Role.SCENERY, tag = this)

    /** The pose before the last tick, for drawing between two ticks. */
    var lastPos: Vec2 = at
        private set
    var lastAngle: Double = 0.0
        private set

    /** 1 right after a hard impact, then fading to 0. */
    var glow: Double = 0.0

    fun remember(fade: Double) {
        lastPos = body.pos
        lastAngle = body.angle
        glow *= fade
    }
}
