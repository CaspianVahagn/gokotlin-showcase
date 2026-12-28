package physics.ui

import gokotlin.concurrent.*
import kotlin.test.*
import go.time.sleep

/** A window that draws at once: what was marked last, and how many frames it took. */
private class FakeWindow(rate: Int, private val loses: Int = 0) {
    val position = AtomicLong()
    val shown = AtomicLong()
    val frames = AtomicLong()
    val asked = AtomicLong()
    val pacer: Pacer = Pacer(rate, { ask() }, { _, _ -> })

    private fun ask() {
        // As gogpu does while the desktop holds a frame: the first requests are forgotten.
        if (asked.add(1L) % (loses + 1) != 0L) return
        pacer.begun()
        shown.store(position.load())
        frames.add(1L)
    }

    /** Moves the pointer [count] times, one every millisecond. */
    fun move(count: Int) {
        repeat(count) {
            position.add(1L)
            pacer.mark()
            sleep(1.milliseconds)
        }
    }
}

@Test
fun aThousandMovesBetweenTwoFramesAreOneFrameWithTheLastPosition() {
    val w = FakeWindow(rate = 10)
    w.pacer.start()
    w.move(1)
    sleep(10.milliseconds)
    assertEquals(1L, w.frames.load())
    repeat(1000) { w.position.add(1L); w.pacer.mark() }
    sleep(150.milliseconds)
    assertEquals(2L, w.frames.load())
    assertEquals(1001L, w.shown.load())
    w.pacer.stop()
}

@Test
fun sixtyFramesPerSecondAtMostAndNoneAtRest() {
    val w = FakeWindow(rate = 60)
    w.pacer.start()
    val time = physics.stopwatch()
    w.move(600)
    val most = (time() * 60.0).toInt() + 2
    sleep(40.milliseconds)
    val drawn = w.frames.load()
    assertTrue(drawn <= most && drawn > most * 2 / 3, "$drawn frames, at most $most")
    assertEquals(600L, w.shown.load(), "the last position is shown")
    sleep(100.milliseconds)
    assertEquals(drawn, w.frames.load(), "frames at rest")
    w.pacer.stop()
}

@Test
fun aForgottenRequestIsRepeated() {
    val w = FakeWindow(rate = 60, loses = 3)
    w.pacer.start()
    w.move(1)
    sleep(80.milliseconds)
    assertEquals(1L, w.frames.load())
    assertEquals(4L, w.asked.load())
    assertEquals(1L, w.shown.load())
    w.pacer.stop()
}
