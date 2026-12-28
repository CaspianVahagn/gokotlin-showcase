package natsgokt.server

import go.time.Duration
import go.time.now
import go.time.since
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.onAfter

/**
 * How long one producer may wait at the stall gates of its subscribers (nats-server's `stalledWait`): [shortest] per delivery,
 * [longest] when the subscriber is at its limit, [total] for everything it delivers from one read. Owned by the producer's reader
 * goroutine.
 */
class StallBudget(
    private val shortest: Duration = 2.milliseconds,
    private val longest: Duration = 5.milliseconds,
    private val total: Duration = 10.milliseconds,
) {
    /** Nanoseconds waited since the last [reset]. */
    var spent = 0L
        private set

    val exhausted: Boolean get() = spent >= total.toLong()

    fun reset() {
        spent = 0
    }

    /** Returns when [gate] is closed, at the latest after the time that is left for one delivery. */
    fun await(gate: Chan<Unit>, atLimit: Boolean) {
        val ttl = minOf(if (atLimit) longest.toLong() else shortest.toLong(), total.toLong() - spent)
        val start = now()
        select {
            onReceive(gate) {}
            onAfter(Duration(ttl)) {}
        }
        spent += since(start).toLong()
    }
}
