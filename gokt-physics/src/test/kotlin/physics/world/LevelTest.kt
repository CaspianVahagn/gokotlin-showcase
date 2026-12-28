package physics.world

import kotlin.math.abs
import kotlin.test.*
import physics.engine.*

private val wood = Material()

private fun near(expected: Double, actual: Double) {
    assertTrue(abs(expected - actual) < 1e-9, "expected $expected but was $actual")
}

@Test
fun bricksReadAsWritten() {
    val b = wood box 1.5.m x 0.5.m
    near(1.5, b.width)
    near(0.5, b.height)
    near(0.8, (wood ball 0.4.m).height)
    near(2.0, (wood box 2.m).height)
}

@Test
fun pyramidStandsOnItsOriginWithoutOverlap() {
    val pieces = Level("p") { pyramid(rows = 4) { wood box 1.m } }.pieces(10 y 2)
    assertEquals(10, pieces.size)
    near(2.5, pieces.first().body.pos.y)
    near(10.0, pieces.last().body.pos.x)
    near(5.5, pieces.last().body.pos.y)
    val m = Manifold()
    for (a in pieces) for (b in pieces) {
        if (a === b) continue
        collide(a.body, b.body, m)
        for (i in 0 until m.count) assertTrue(m.points[i].gap > -1e-9, "overlap of ${m.points[i].gap}")
    }
}

@Test
fun randomLevelsAreTheSameEveryTime() {
    val l = Level("r") { tower(floors = 5) { wood box (1.m..2.m).random() x 0.5.m } }
    val a = l.pieces(0 y 0).map { it.brick.width }
    assertEquals(a, l.pieces(0 y 0).map { it.brick.width })
    assertTrue(a.distinct().size == 5 && a.all { it >= 1.0 && it <= 2.0 })
}

@Test
fun coursesAreCentredAndStacked() {
    val pieces = Level("s") {
        stack(at = 3.m) {
            course(2, gap = 1.m) { wood box 0.5.m x 2.m }
            course(1) { wood box 2.m x 0.2.m }
        }
    }.pieces(0 y 0)
    assertEquals(listOf(2.25, 3.75, 3.0), pieces.map { it.body.pos.x })
    near(2.1, pieces.last().body.pos.y)
}
