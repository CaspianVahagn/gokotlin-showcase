package physics.world

import physics.engine.Vec2
import kotlin.math.max
import go.math.rand.v2.Rand
import go.math.rand.v2.newPCG
import go.math.rand.v2.new as newRand

/** A named arrangement of targets. The block runs every time the level starts, with the same random numbers. */
class Level(val name: String, private val build: LevelScope.() -> Unit) {
    /** The pieces, standing on the point [origin]. */
    fun pieces(origin: Vec2): List<Piece> {
        val scope = LevelScope(origin)
        scope.(build)()
        return scope.pieces
    }
}

@WorldDsl
class LevelScope(private val origin: Vec2) {
    internal val pieces = mutableListOf<Piece>()
    private val random: Rand = newRand(newPCG(2026u, 7u))

    fun Span.random(): Meters = at(random.float64()).m

    fun oneOf(vararg materials: Material): Material = materials[random.intN(materials.size)]

    /** Courses of bricks on top of each other, centred on [at] (0 is the middle of the platform). */
    fun stack(at: Meters = 0.m, courses: StackScope.() -> Unit) {
        StackScope(origin + Vec2(at.v, 0.0), pieces).courses()
    }

    /** One brick fewer in every course. */
    fun pyramid(rows: Int, at: Meters = 0.m, brick: () -> Brick) = stack(at) {
        for (n in rows downTo 1) course(n, brick = brick)
    }

    fun tower(floors: Int, at: Meters = 0.m, brick: () -> Brick) = stack(at) {
        repeat(floors) { course(1, brick = brick) }
    }

    fun wall(columns: Int, rows: Int, at: Meters = 0.m, brick: () -> Brick) = stack(at) {
        repeat(rows) { course(columns, brick = brick) }
    }
}

@WorldDsl
class StackScope(private val base: Vec2, private val pieces: MutableList<Piece>) {
    private var top = 0.0

    /** [count] bricks side by side, centred, [gap] apart. */
    fun course(count: Int, gap: Meters = 0.02.m, brick: () -> Brick) {
        val bricks = List(count) { brick() }
        var x = -(bricks.sumOf { it.width } + gap.v * (count - 1)) / 2.0
        for (b in bricks) {
            pieces.add(Piece(Role.TARGET, b, base + Vec2(x + b.width / 2.0, top + b.height / 2.0)))
            x += b.width + gap.v
        }
        top += bricks.maxOf { it.height }
    }
}
