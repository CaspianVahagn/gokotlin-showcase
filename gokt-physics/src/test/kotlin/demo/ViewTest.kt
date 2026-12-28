package demo

import kotlin.math.abs
import kotlin.test.*
import physics.engine.Vec2
import physics.engine.y
import physics.sim.*
import physics.ui.Pen
import go.github.com.gogpu.gg.newContext

@Test
fun holdingLongerChargesMore() {
    var time = 0.0
    val shots = mutableListOf<Fire>()
    val view = View(clock = { time }, fire = { shots.add(it) })
    for (hold in listOf(0.0, 0.3, 0.6, 5.0)) {
        view.press()
        time += hold
        view.release()
        time += 1.0
    }
    assertEquals(4, shots.size)
    assertTrue(shots.zipWithNext { a, b -> a.charge < b.charge }.all { it })
    assertEquals(1.0, shots.last().charge)
    view.release()
    assertEquals(4, shots.size, "a release without a press fires nothing")
}

@Test
fun theCannonAimsAtTheMouse() {
    val view = View(clock = { 0.0 }, fire = { })
    view.aimAt(1200 y 100)
    val high = view.aim
    view.aimAt(1200 y 400)
    assertTrue(high > view.aim)
    view.aimAt(0 y 0)
    assertTrue(abs(view.aim) < 1.5, "it cannot turn backwards")
}

/** A view that has drawn one frame in a window of [width] x [height] logical pixels. */
private fun viewOf(width: Int, height: Int): View {
    val view = View(clock = { 0.0 }, fire = { })
    view.draw(Pen(newContext(width, height), width.toDouble(), height.toDouble()))
    return view
}

@Test
fun theAimDependsOnThePlaceInThePictureNotOnTheSizeOfTheWindow() {
    // The same place of the picture at 1280x720, in a smaller window, and at a scale of 1.25 and 1.5 (logical pixels).
    val expected = viewOf(1280, 720).apply { aimAt(900 y 200) }.aim
    for (k in listOf(0.5, 0.8, 2.0 / 3.0, 2.0)) {
        val view = viewOf((1280 * k).toInt(), (720 * k).toInt())
        view.aimAt((900 * k) y (200 * k))
        assertTrue(abs(view.aim - expected) < 0.01, "factor $k: ${view.aim}, not $expected")
    }
}

@Test
fun theCannonNeverJumps() {
    val view = viewOf(1280, 720)
    // Across, along and through the cannon, one pixel at a time: it turns by a few hundredths at most.
    val paths = listOf<(Int) -> Vec2>({ it y 416 }, { 60 y it }, { 170 y it }, { 171 y it }, { it y it }, { it y 700 - it })
    for ((n, path) in paths.withIndex()) {
        view.aimAt(path(0))
        for (i in 1..700) {
            val before = view.aim
            view.aimAt(path(i))
            assertTrue(abs(view.aim - before) < 0.035, "path $n: from $before to ${view.aim} at ${path(i)}")
        }
    }
}

@Test
fun pressingWhereTheMouseIsDoesNotTurnTheCannon() {
    val view = viewOf(1280, 720)
    view.aimAt(640 y 300)
    val aim = view.aim
    view.aimAt(640 y 300)
    view.press()
    assertEquals(aim, view.aim)
    view.aimAt(-500 y 5000) // outside the window, with the button held
    val shot = view.release()
    assertNotNull(shot)
    assertEquals(-0.4, shot.angle)
}

@Test
fun losingTheFocusLetsGoWithoutAShot() {
    val shots = mutableListOf<Fire>()
    val view = View(clock = { 0.0 }, fire = { shots.add(it) })
    view.press()
    view.cancel()
    assertFalse(view.animated)
    assertNull(view.release())
    assertTrue(shots.isEmpty())
}

@Test
fun everyLevelStandsUntilItIsShotAt() {
    for (level in arena.levels.indices) {
        val game = Game(arena)
        repeat(level) { game.handle(NextLevel) }
        val before = game.snapshot()
        repeat(600) { game.tick() }
        val after = game.snapshot()
        assertFalse(after.awake, "${after.level} comes to rest")
        for (i in before.pieces.indices) {
            val moved = (after.pieces[i].pos - before.pieces[i].pos).length
            assertTrue(moved < 0.1, "${after.level}: piece $i moved $moved m")
        }
    }
}

@Test
fun optionsAreParsed() {
    val o = parse(arrayOf("--screenshot", "a.png", "--shot", "90,0.5", "--ticks", "7", "--fps", "0", "--log", "-"))
    assertEquals("a.png", o.screenshot)
    assertEquals(7, o.ticks)
    assertEquals(0, o.fps)
    assertEquals("-", o.log)
    assertEquals(60, Options().fps)
    assertTrue(abs(o.shots[0].angle - kotlin.math.PI / 2) < 1e-9)
    assertFailsWith<IllegalArgumentException> { parse(arrayOf("--ticks")) }
    assertFailsWith<IllegalArgumentException> { parse(arrayOf("--shot", "1")) }
    assertFailsWith<IllegalArgumentException> { parse(arrayOf("--nonsense")) }
}
