package physics.world

import physics.engine.Bounds
import physics.engine.Vec2
import physics.engine.y
import gokotlin.concurrent.seconds
import go.time.Duration

/** The numbers of the running game; the receiver of the rules. */
class Board {
    var score: Int = 0
    var shots: Int = 0

    /** Targets still in the world. */
    var standing: Int = 0
}

/**
 * The description of a game, written with [world]:
 *
 *     val arena = world {
 *         gravity = 0 y -9.81
 *         bounds(-20.m..40.m, -10.m..30.m)
 *         val wood = material { density = 0.6; friction = 0.6; color = 0xD9A566 }
 *         platform(wood box 12.m x 0.5.m) { at(10.m, 0.m) }
 *         cannon(iron ball 0.4.m) { at(-12.m, 1.m); speed = 8.mps..34.mps }
 *         level("Pyramid") { pyramid(rows = 6) { wood box 1.m } }
 *         onRemoved { if (it.role == Role.TARGET) score += 1 }
 *     }
 */
@WorldDsl
class Arena {
    var gravity: Vec2 = 0 y -9.81
    var region: Bounds = Bounds(-20.0, 20.0, -10.0, 30.0)
        private set
    var ticksPerSecond: Int = 120
    var gun: Cannon = Cannon(Brick(Material(), physics.engine.Circle(0.4)))
        private set
    val levels = mutableListOf<Level>()
    val scenery = mutableListOf<Piece>()

    internal var removedRule: Board.(Piece) -> Unit = {}
    internal var clearedRule: Board.() -> Boolean = { standing == 0 }

    fun bounds(x: Span, y: Span) {
        region = Bounds(x.from, x.to, y.from, y.to)
    }

    fun material(block: Material.() -> Unit): Material = Material().apply(block)

    /** Something fixed; the levels stand on the first platform. */
    fun platform(brick: Brick, block: Place.() -> Unit) {
        scenery.add(Piece(Role.SCENERY, brick, Place().apply(block).pos))
    }

    fun cannon(ball: Brick, block: Cannon.() -> Unit) {
        gun = Cannon(ball).apply(block)
    }

    fun level(name: String, block: LevelScope.() -> Unit) {
        levels.add(Level(name, block))
    }

    /** Called with every piece that left the bounds. */
    fun onRemoved(rule: Board.(Piece) -> Unit) {
        removedRule = rule
    }

    /** When a level is won; by default when no target is left. */
    fun clearedWhen(rule: Board.() -> Boolean) {
        clearedRule = rule
    }

    /** The middle of the upper side of the first platform. */
    val stage: Vec2
        get() {
            val p = scenery.first()
            return p.body.pos + Vec2(0.0, p.brick.height / 2.0)
        }
}

@WorldDsl
open class Place {
    var pos: Vec2 = Vec2.ZERO
        private set

    fun at(x: Meters, y: Meters) {
        pos = Vec2(x.v, y.v)
    }
}

@WorldDsl
class Cannon(val ball: Brick) : Place() {
    var speed: Span = 8.mps..30.mps
    var chargeTime: Duration = 1.seconds
    var barrel: Meters = 1.6.m

    /** With more balls in the world, the oldest one goes. */
    var maxBalls: Int = 6
}

fun world(block: Arena.() -> Unit): Arena = Arena().apply(block)
