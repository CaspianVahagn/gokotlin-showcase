package physics.ui

import kotlin.math.max
import physics.engine.Vec2
import physics.stopwatch

/** What the window did in one second. All times are milliseconds. */
class FrameReport(
    /** Frames per second; pauses in which nothing changed do not count. */
    val fps: Double,
    /** The time from one frame to the next: the middle one, the 95th percentile and the longest. */
    val p50: Double,
    val p95: Double,
    val longest: Double,
    /** The longest time that drawing one frame took. */
    val draw: Double,
    /** The longest time from a pointer event to the end of the frame that shows it. */
    val delay: Double,
    val movesPerFrame: Double,
    /** Seconds in which frames followed each other. */
    val active: Double,
)

/**
 * Measures the frames of a window. Only the input handlers and the drawing touch it, and gogpu never runs these at
 * the same time.
 */
class Frames internal constructor(private val cap: Int) {
    private val clock = stopwatch()
    private val intervals = mutableListOf<Double>()
    private val recent = mutableListOf<Double>()
    private var began = 0.0
    private var reported = 0.0
    private var waitingSince = -1.0
    private var moves = 0
    private var count = 0
    private var draw = 0.0
    private var delay = 0.0

    /** The numbers of the last full second. */
    var report = FrameReport(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        private set

    /** The times between the last frames, oldest first. */
    val history: List<Double> get() = recent

    /** The size, scale and graphics API of the window, and the highest rate asked for. */
    var surface = ""
        private set
    var pointer = Vec2.ZERO
        private set
    val limit: String get() = if (cap > 0) cap.toString() else "display"

    internal fun pointed(at: Vec2) {
        pointer = at
        moves++
        if (waitingSince < 0.0) waitingSince = clock()
    }

    internal fun begin(afterPause: Boolean, surface: String) {
        val now = clock()
        this.surface = surface
        if (!afterPause) {
            val ms = (now - began) * 1000.0
            intervals.add(ms)
            recent.add(ms)
            if (recent.size > 100) recent.removeAt(0)
        }
        began = now
    }

    /** Ends a frame; true when a second is over and [report] is new. */
    internal fun end(): Boolean {
        val now = clock()
        count++
        draw = max(draw, (now - began) * 1000.0)
        if (waitingSince >= 0.0) delay = max(delay, (now - waitingSince) * 1000.0)
        waitingSince = -1.0
        if (now - reported < 1.0 || intervals.isEmpty()) return false
        val sorted = intervals.sorted()
        val total = sorted.sum()
        report = FrameReport(
            fps = 1000.0 * sorted.size / total,
            p50 = sorted[sorted.size / 2],
            p95 = sorted[sorted.size * 95 / 100],
            longest = sorted.last(),
            draw = draw,
            delay = delay,
            movesPerFrame = moves.toDouble() / count,
            active = total / 1000.0,
        )
        intervals.clear()
        reported = now
        moves = 0
        count = 0
        draw = 0.0
        delay = 0.0
        return true
    }
}
