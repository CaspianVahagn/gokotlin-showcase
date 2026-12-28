package demo

import physics.sim.Fire
import physics.ui.*
import kotlin.math.PI
import go.fmt.fprintln
import go.os.File
import go.os.create
import go.os.stderr
import go.os.stdout
import go.strconv.formatFloat

fun fixed(v: Double, digits: Int): String = formatFloat(v, 'f'.code.toUByte(), digits, 64)

fun degrees(radians: Double): Double = radians * 180.0 / PI

/** What goes on in the game, for the panel of F3 and for a log: both show the same numbers of the last second. */
class Debug(private val view: View, private val frames: Frames, private val clock: () -> Double, private val log: Log) {
    private var ticksPerSecond = 0.0
    private var tickMillis = 0.0

    /** A second is over. */
    fun update(r: FrameReport) {
        ticksPerSecond = if (r.active > 0.0) view.ticks / r.active else 0.0
        tickMillis = view.longestTick / 1000.0
        view.ticks = 0
        view.longestTick = 0.0
        write(
            "fps ${fixed(r.fps, 1)} of ${frames.limit}, frame ${times(r)} ms, drawing ${fixed(r.draw, 1)} ms, " +
                "pointer ${fixed(r.delay, 1)} ms at ${place()} with ${fixed(r.movesPerFrame, 1)} moves a frame, " +
                "ticks ${fixed(ticksPerSecond, 0)}/s of ${fixed(tickMillis, 2)} ms, ${view.dropped} dropped, " +
                "tick ${view.shown?.tick ?: 0}, bodies ${view.shown?.pieces?.size ?: 0}, " +
                "aim ${fixed(degrees(view.aim), 1)}°, charge ${fixed(view.charge, 2)}, ${frames.surface}",
        )
    }

    fun shot(s: Fire) = write("shot ${describe(s)}, charge ${fixed(s.charge, 2)}")

    fun write(line: String) = log.write("${fixed(clock(), 3)} $line")

    /** Shows or hides the numbers. */
    fun toggle() { view.numbers = if (view.numbers == null) { { rows() } } else null }

    private fun Panel.rows() {
        val r = frames.report
        stat("frames per second", "${fixed(r.fps, 1)} of ${frames.limit}")
        stat("frame p50 / p95 / max", "${times(r)} ms")
        graph(frames.history, 50.0)
        stat("drawing, longest", "${fixed(r.draw, 1)} ms")
        stat("pointer to frame, longest", "${fixed(r.delay, 1)} ms")
        stat("moves per frame", fixed(r.movesPerFrame, 1))
        stat("pointer", place())
        stat("ticks per second", fixed(ticksPerSecond, 0))
        stat("tick, longest", "${fixed(tickMillis, 2)} ms")
        stat("ticks dropped", view.dropped)
        stat("aim, charge", "${fixed(degrees(view.aim), 1)}°, ${fixed(view.charge, 2)}")
        stat("last shot", view.lastShot?.let { describe(it) } ?: "-")
        stat("window", frames.surface)
    }

    private fun times(r: FrameReport) = "${fixed(r.p50, 1)} / ${fixed(r.p95, 1)} / ${fixed(r.longest, 1)}"
    private fun place() = "${frames.pointer.x.toInt()}, ${frames.pointer.y.toInt()}"
    private fun describe(s: Fire) = "${fixed(view.speedOf(s.charge), 1)} m/s at ${fixed(degrees(s.angle), 1)}°"
}

/** Writes lines to a file, to the standard output (`-`) or nowhere (an empty path), each at once: a crash loses none. */
class Log(path: String) {
    private val out: File? = when (path) {
        "" -> null
        "-" -> stdout
        else -> create(path)
    }

    fun write(line: String) {
        out?.let { fprintln(it, line) }
    }

    /** An error also goes to the standard error. */
    fun error(message: String) {
        fprintln(stderr, "gokt-physics: $message")
        write("error: $message")
    }
}
