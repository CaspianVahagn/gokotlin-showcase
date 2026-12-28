package physics.sim

import gokotlin.concurrent.*
import kotlin.test.*
import kotlin.math.abs
import physics.engine.Circle
import physics.engine.y
import physics.world.*
import go.context.background
import go.runtime.numGoroutine
import go.time.sleep

private fun testArena() = world {
    bounds(-20.m..30.m, -5.m..30.m)
    val wood = material { density = 0.6 }
    platform(wood box 8.m x 0.5.m) { at(8.m, 0.m) }
    cannon(material { density = 4.0 } ball 0.4.m) { at(-8.m, 1.m); maxBalls = 2 }
    level("One") { pyramid(rows = 4) { wood box 1.m } }
    level("Two") { tower(floors = 3) { wood box 1.m } }
    onRemoved { if (it.role == Role.TARGET) score += 10 }
}

/** Everything that a snapshot shows of the pieces. */
private fun picture(s: Snapshot): String = s.pieces.joinToString { "${it.id}:${it.pos.x},${it.pos.y},${it.angle}" }

@Test
fun equalCommandsGiveEqualSnapshots() {
    fun play(): List<String> {
        val g = Game(testArena())
        return List(400) { tick ->
            if (tick == 20) g.handle(Fire(0.2, 1.0))
            if (tick == 90) g.handle(Fire(0.15, 0.7))
            g.tick()
            picture(g.snapshot())
        }
    }
    val first = play()
    assertEquals(first, play())
    assertNotEquals(first[100], first[300])
}

@Test
fun shotsKnockTargetsDownAndCount() {
    val g = Game(testArena())
    repeat(5) { shot ->
        g.handle(Fire(0.1 + shot * 0.03, 1.0))
        repeat(240) { g.tick() }
    }
    val s = g.snapshot()
    assertEquals(5, s.shots)
    assertTrue(s.score > 0 && s.score % 10 == 0, "score ${s.score}")
    assertTrue(s.pieces.count { it.role == Role.BALL } <= 2)
}

@Test
fun clearedLevelIsFollowedByTheNext() {
    val arena = testArena()
    arena.clearedWhen { shots == 1 }
    val g = Game(arena)
    g.handle(Fire(1.0, 0.0))
    g.tick()
    assertTrue(g.snapshot().cleared)
    repeat(200) { g.tick() }
    assertEquals("Two", g.snapshot().level)
    assertEquals(3, g.snapshot().standing)
}

@Test
fun restartKeepsTheLevelAndClearsTheScore() {
    val g = Game(testArena())
    g.handle(NextLevel)
    g.handle(Fire(0.2, 1.0))
    repeat(200) { g.tick() }
    g.handle(Restart)
    val s = g.snapshot()
    assertEquals("Two", s.level)
    assertEquals(0, s.shots)
    assertEquals(0, s.score)
    assertEquals(4, s.pieces.size)
}

@Test
fun simulationTicksInItsGoroutineAndEnds() {
    val before = numGoroutine()
    val (ctx, cancel) = background().withCancel()
    val sim = Simulation(testArena())
    val seen = Chan<Unit>(1)
    sim.start(ctx) { select { onSend(seen, Unit) { }; default { } } }
    assertTrue(sim.send(Fire(0.2, 1.0)))
    // Nobody reads the snapshots for a while: the simulation goes on and keeps the latest.
    sleep(300.milliseconds)
    val s = sim.snapshots.receive()
    assertTrue(s.tick > 10, "tick ${s.tick}")
    assertEquals(1, s.shots)
    cancel()
    for (rest in sim.snapshots) assertTrue(rest.tick >= s.tick)
    var tries = 0
    while (numGoroutine() > before && tries < 100) {
        sleep(5.milliseconds)
        tries++
    }
    assertEquals(before, numGoroutine(), "goroutines left")
}

@Test
fun worldAtRestSendsNothing() {
    val (ctx, cancel) = background().withCancel()
    defer { cancel() }
    val sim = Simulation(testArena())
    sim.start(ctx)
    var last = sim.snapshots.receive()
    while (last.awake || last.tick == 0) last = sim.snapshots.receive()
    sleep(100.milliseconds)
    select {
        onReceive(sim.snapshots) { s -> fail("tick ${s.tick} of a world at rest") }
        default { }
    }
    sim.send(Fire(0.2, 1.0))
    assertTrue(sim.snapshots.receive().awake, "a shot wakes it")
}

@Test
fun everyTickIsDeliveredAndEvenlySpaced() {
    val (ctx, cancel) = background().withCancel()
    defer { cancel() }
    val sim = Simulation(testArena())
    sim.start(ctx)
    sim.send(Fire(0.2, 1.0))
    sim.snapshots.receive()
    var last = sim.snapshots.receive()
    repeat(30) {
        val s = sim.snapshots.receive()
        assertEquals(last.tick + 1, s.tick)
        assertTrue(abs(s.at - last.at - 1.0 / 120.0) < 1e-9, "tick ${s.tick} is ${s.at - last.at} s after the one before")
        last = s
    }
}

@Test
fun aFailureEndsTheSimulationAndIsReported() {
    val arena = testArena()
    arena.clearedWhen { throw IllegalStateException("broken rule") }
    val (ctx, cancel) = background().withCancel()
    defer { cancel() }
    val failures = Chan<Throwable>(1)
    val sim = Simulation(arena)
    sim.start(ctx, onFailure = { failures.send(it) })
    assertEquals("broken rule", failures.receive().message)
    for (s in sim.snapshots) assertEquals(0, s.tick) // and the channel is closed
}

/** Where a ball of 10 m/s is seen at each of [frames] frames per second; the ticks are computed up to 6 ms late. */
private fun seen(frames: Int): List<Double> {
    val timeline = Timeline(120)
    val out = mutableListOf<Double>()
    var tick = 0
    for (frame in 0 until frames) {
        val now = 1.0 + frame / frames.toDouble()
        while (true) {
            val at = tick / 120.0
            if (at + tick * 7 % 4 * 0.002 > now) break
            val ball = PieceView(1, Role.BALL, Circle(0.4), 0, (at * 10.0) y 0, 0.0, (at * 10.0 - 10.0 / 120.0) y 0, 0.0, 0.0, false)
            timeline.add(Snapshot(tick, at, listOf(ball), "", 1, 0, 0, 0, false, true, 0.0))
            tick++
        }
        timeline.advance(now - 2.0 / 120.0)
        out.add(timeline.shown!!.pieces[0].posAt(timeline.share).x)
    }
    assertEquals(0, timeline.dropped)
    return out
}

@Test
fun motionIsEvenAtEveryFrameRate() {
    for (frames in listOf(50, 60, 100, 144)) {
        val x = seen(frames)
        for (i in 1 until x.size) {
            val step = x[i] - x[i - 1]
            assertTrue(abs(step - 10.0 / frames) < 1e-6, "$frames frames per second: step $i is $step m")
        }
    }
}

@Test
fun aTimelineCountsLostTicksAndEndsAtTheLast() {
    val timeline = Timeline(120)
    fun add(tick: Int) = timeline.add(Snapshot(tick, tick / 120.0, listOf(), "", 1, 0, 0, 0, false, true, 0.0))
    add(1)
    add(2)
    add(5)
    assertEquals(2, timeline.dropped)
    timeline.advance(1.0)
    assertEquals(5, timeline.shown!!.tick)
    assertEquals(1.0, timeline.share)
    assertFalse(timeline.goesOnAfter(1.0))
    assertTrue(timeline.goesOnAfter(0.0))
}
