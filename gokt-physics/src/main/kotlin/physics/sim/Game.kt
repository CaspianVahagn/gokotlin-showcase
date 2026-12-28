package physics.sim

import physics.engine.Vec2
import physics.engine.World
import physics.engine.rotation
import physics.world.Arena
import physics.world.Board
import physics.world.Level
import physics.world.Piece
import physics.world.Role
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** Impacts below this speed (m/s) leave no mark. */
private const val HARD = 2.0

/** Seconds between a cleared level and the next one. */
private const val PAUSE = 1.6

/** Seconds until the glow of a hit has faded to a third. */
private const val GLOW = 0.35

/**
 * The rules on top of the engine: levels, shots, score. It is plain sequential code without a clock: the same
 * commands at the same ticks give the same snapshots. [Simulation] runs it in a goroutine.
 */
class Game(private val arena: Arena) {
    private val dt = 1.0 / arena.ticksPerSecond
    private val fade = exp(-dt / GLOW)
    private val world = World(arena.gravity, arena.region)
    private val board = Board()
    private val pieces = mutableListOf<Piece>()
    private var number = 0
    private var ticks = 0
    private var pauseLeft = 0.0
    private var cleared = false
    private var glowing = false

    /** The hard impacts of the last tick. */
    val hits = mutableListOf<Hit>()

    private val level: Level get() = arena.levels[number % arena.levels.size]

    /** Whether a tick would change anything. */
    val busy: Boolean get() = world.awake || cleared || glowing

    init {
        start()
    }

    private fun start() {
        world.clear()
        pieces.clear()
        cleared = false
        for (p in arena.scenery) enter(Piece(Role.SCENERY, p.brick, p.body.pos))
        for (p in level.pieces(arena.stage)) enter(p)
        board.standing = pieces.count { it.role == Role.TARGET }
    }

    private fun enter(p: Piece) {
        pieces.add(p)
        world.add(p.body)
    }

    fun handle(c: Command) {
        when (c) {
            is Fire -> fire(c)
            NextLevel -> {
                number++
                start()
            }
            Restart -> {
                board.score = 0
                board.shots = 0
                start()
            }
        }
    }

    private fun fire(c: Fire) {
        val cannon = arena.gun
        val balls = pieces.filter { it.role == Role.BALL }
        if (balls.size >= cannon.maxBalls) {
            world.remove(balls.first().body)
            pieces.remove(balls.first())
        }
        val direction = rotation(c.angle).xAxis
        val ball = Piece(Role.BALL, cannon.ball, cannon.pos + direction * cannon.barrel.v)
        ball.body.velocity = direction * cannon.speed.at(max(0.0, min(c.charge, 1.0)))
        enter(ball)
        board.shots++
    }

    fun tick() {
        ticks++
        glowing = false
        hits.clear()
        for (p in pieces) {
            p.remember(fade)
            if (p.glow > 0.05) glowing = true
        }
        world.step(dt)
        for (i in world.impacts) {
            if (i.speed < HARD) continue
            val a = i.a.tag as Piece
            val b = i.b.tag as Piece
            val glow = min(1.0, i.speed / 12.0)
            a.glow = max(a.glow, glow)
            b.glow = max(b.glow, glow)
            hits.add(Hit(touching(a, b), i.speed))
        }
        if (world.removed.isNotEmpty()) drop()
        advance()
    }

    private fun touching(a: Piece, b: Piece): Vec2 = when {
        a.role == Role.SCENERY -> b.body.pos
        b.role == Role.SCENERY -> a.body.pos
        else -> (a.body.pos + b.body.pos) * 0.5
    }

    private fun drop() {
        val rule = arena.removedRule
        for (b in world.removed) {
            val p = b.tag as Piece
            if (p.role == Role.TARGET) board.standing--
            board.(rule)(p)
        }
        pieces.removeAll { it.body.removed }
    }

    private fun advance() {
        val rule = arena.clearedRule
        if (!cleared && board.(rule)()) {
            cleared = true
            pauseLeft = PAUSE
        }
        if (cleared) {
            pauseLeft -= dt
            if (pauseLeft <= 0.0) handle(NextLevel)
        }
    }

    fun snapshot(at: Double = ticks * dt, tickMicros: Double = 0.0) = Snapshot(
        tick = ticks,
        at = at,
        pieces = pieces.map { p ->
            val b = p.body
            PieceView(b.id, p.role, b.shape, p.brick.material.color, b.pos, b.angle, p.lastPos, p.lastAngle, p.glow, b.asleep)
        },
        level = level.name,
        levelNumber = number % arena.levels.size + 1,
        score = board.score,
        shots = board.shots,
        standing = board.standing,
        cleared = cleared,
        awake = world.awake,
        tickMicros = tickMicros,
    )
}
