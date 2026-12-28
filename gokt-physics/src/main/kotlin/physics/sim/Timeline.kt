package physics.sim

import kotlin.math.max
import kotlin.math.min

/**
 * The snapshots that a view has taken, played back by their own time: frames may come at any moment, and the motion
 * between them stays even, because every tick is there and has its place on the clock.
 */
class Timeline(private val ticksPerSecond: Int) {
    /** The snapshot that is shown, and those that follow it. */
    private val snapshots = mutableListOf<Snapshot>()

    /** The snapshot of the moment of the last [advance]. */
    val shown: Snapshot? get() = snapshots.firstOrNull()

    /** How much of the tick that ends with [shown] has passed, 0 to 1. */
    var share = 0.0
        private set

    /** Ticks that got lost between the simulation and this view. */
    var dropped = 0
        private set

    fun add(s: Snapshot) {
        if (snapshots.isNotEmpty()) dropped += max(0, s.tick - snapshots.last().tick - 1)
        snapshots.add(s)
    }

    /** Goes on to the tick that ends at or after [time]; [passed] gets every snapshot that is left behind. */
    fun advance(time: Double, passed: (Snapshot) -> Unit = {}) {
        while (snapshots.size > 1 && snapshots[0].at < time) passed(snapshots.removeAt(0))
        val s = shown ?: return
        share = max(0.0, min(1.0 - (s.at - time) * ticksPerSecond, 1.0))
    }

    /** Whether there is more to show after [time]. */
    fun goesOnAfter(time: Double): Boolean = snapshots.isNotEmpty() && time < snapshots.last().at
}
