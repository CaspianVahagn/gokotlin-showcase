package physics.ui

import gokotlin.concurrent.*
import go.time.now
import go.time.since
import go.time.until

/** After so long without a frame it is worth telling. */
private const val STALL_SECONDS = 2.0

/**
 * Asks for frames: any number of [mark]s, from any goroutine, become at most [rate] calls of [ask] per second, evenly
 * spaced. A rate of 0 asks at once; the display is the limit then. Without marks nothing runs.
 *
 * gogpu forgets a request that comes while the desktop still holds the last frame. So [ask] is repeated until
 * the frame has begun. When that takes two seconds, [stalled] is told, and again when the frame has come at last (`over`).
 */
internal class Pacer(rate: Int, private val ask: () -> Unit, private val stalled: (seconds: Double, over: Boolean) -> Unit) {
    private val period = if (rate > 0) 1.seconds / rate else 0.seconds

    /** When nothing was marked for so long after a frame, there was a pause. */
    private val pause = if (rate > 0) period else 20.milliseconds
    private val stale = Chan<Unit>(1)
    private val frames = Chan<Unit>(1)
    private val ended = Chan<Unit>()
    private val quit = Chan<Unit>()
    private var running = false

    /** True when the last request came after a pause, so that the time since the frame before it says nothing. */
    val resumed = AtomicBoolean(true)

    /** The picture is out of date. Never blocks. */
    fun mark() = signal(stale)

    /** A frame has begun; it shows everything marked until now. */
    fun begun() = signal(frames)

    private fun signal(ch: Chan<Unit>) {
        select {
            onSend(ch, Unit) { }
            default { }
        }
    }

    private fun clear(ch: Chan<Unit>) {
        select {
            onReceive(ch) { }
            default { }
        }
    }

    /** Starts asking; false when it had been started before. */
    fun start(): Boolean {
        if (running) return false
        running = true
        go {
            defer { ended.close() }
            var due = now()
            while (true) {
                val free = now()
                select {
                    onReceive(quit) { return@go }
                    onReceive(stale) { }
                }
                if (since(free) > pause) resumed.store(true)
                val early = until(due)
                if (early > 0.seconds) {
                    select {
                        onReceive(quit) { return@go }
                        onAfter(early) { }
                    }
                } else if (since(due) > period) {
                    due = now()
                }
                clear(stale)
                clear(frames)
                ask()
                due = due.add(period)
                if (!awaitFrame()) return@go
            }
        }
        return true
    }

    /** Waits until the frame that was asked for begins; false when the pacer is to stop. */
    private fun awaitFrame(): Boolean {
        val asked = now()
        var late = false
        while (true) {
            select {
                onReceive(quit) { return false }
                onReceive(frames) {
                    if (late) stalled(since(asked).seconds(), true)
                    return true
                }
                onAfter(if (late) 100.milliseconds else 2.milliseconds) {
                    ask()
                    if (!late && since(asked).seconds() > STALL_SECONDS) {
                        late = true
                        stalled(STALL_SECONDS, false)
                    }
                }
            }
        }
    }

    /** No call of [ask] comes after this. */
    fun stop() {
        if (!running) return
        quit.close()
        ended.receive()
    }
}
