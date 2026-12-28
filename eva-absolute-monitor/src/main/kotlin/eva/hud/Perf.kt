package eva.hud

import go.fmt.fprintln
import go.os.getenv
import go.os.stderr
import go.time.now as timeNow

/**
 * Frame timing for diagnosing latency: enabled by the environment variable EVA_PERF=1, silent otherwise.
 * Collects per-phase times of every frame and the delay from the last mouse event to the frame that
 * shows it, and prints a summary (p50 / p99 / max, in milliseconds) to stderr every two seconds.
 */
/** Draw-call counters of the frame in progress (EVA_PERF). */
object DrawCounts {
    var rects = 0
    var polys = 0
    var lines = 0
    var circles = 0
    var texts = 0
    var strokePolys = 0
    var layerBuilds = 0
    fun reset() {
        rects = 0
        polys = 0
        lines = 0
        circles = 0
        texts = 0
        strokePolys = 0
        layerBuilds = 0
    }
    fun text(): String = "rects=" + rects.toString() + " polys=" + polys.toString() + " lines=" + lines.toString() + " circles=" + circles.toString() + " texts=" + texts.toString() + " layerBuilds=" + layerBuilds.toString()
}

class FramePerf {
    val enabled: Boolean = getenv("EVA_PERF") != ""

    /** EVA_STRESS=1: every frame asks for the next at once, so the frame gap is the real cost of a frame (what a stream of mouse moves causes). */
    val stress: Boolean = getenv("EVA_STRESS") != ""
    private val trace: Boolean = getenv("EVA_PERF") == "trace"
    private val start = timeNow()
    private val total = ArrayList<Double>()
    private val build = ArrayList<Double>()
    private val paint = ArrayList<Double>()
    private val gap = ArrayList<Double>()
    private val hover = ArrayList<Double>()
    private var lastFrameAt = -1.0
    private var lastReport = 0.0
    private var eventAt = -1.0
    private var events = 0
    var handled = 0
    var layouts = 0
    var draws = 0
    var ticks = 0

    fun now(): Double = timeNow().sub(start).seconds() * 1000.0

    /** A mouse move arrived at the widget. */
    fun mouseEvent() {
        if (!enabled) return
        if (trace) fprintln(stderr, "T " + now().toInt().toString() + " event")
        events++
        if (eventAt < 0.0) eventAt = now()
    }

    /** One drawn frame: [buildMs] tick + view + layout, [paintMs] painting, [startMs] when it began. */
    fun frame(startMs: Double, buildMs: Double, paintMs: Double) {
        if (!enabled) return
        val end = now()
        if (trace) fprintln(stderr, "T " + startMs.toInt().toString() + " frame begin, end " + end.toInt().toString())
        total.add(buildMs + paintMs)
        build.add(buildMs)
        paint.add(paintMs)
        if (lastFrameAt >= 0.0) gap.add(startMs - lastFrameAt)
        lastFrameAt = startMs
        if (eventAt >= 0.0) {
            hover.add(end - eventAt)
            eventAt = -1.0
        }
        if (end - lastReport > 2000.0) {
            report(end)
            lastReport = end
        }
    }

    private fun report(at: Double) {
        fprintln(stderr, "perf t=" + (at / 1000.0).toInt().toString() + "s frames=" + total.size.toString() + " mouseEvents=" + events.toString() + " handled=" + handled.toString() + " layouts=" + layouts.toString() + " draws=" + draws.toString() + " animTicks=" + ticks.toString())
        fprintln(stderr, "  last frame draw calls: " + DrawCounts.text() + " // " + paintCacheText())
        line("  frame cost  ", total)
        line("  build       ", build)
        line("  paint       ", paint)
        line("  frame gap   ", gap)
        line("  event->paint", hover)
        total.clear()
        build.clear()
        paint.clear()
        gap.clear()
        hover.clear()
        events = 0
        handled = 0
        layouts = 0
        draws = 0
        ticks = 0
    }

    private fun line(name: String, v: ArrayList<Double>) {
        if (v.isEmpty()) return
        val s = v.sorted()
        fprintln(stderr, name + " p50=" + fmt(s[s.size / 2]) + " p99=" + fmt(s[minOf(s.size - 1, s.size * 99 / 100)]) + " max=" + fmt(s[s.size - 1]) + " n=" + s.size.toString())
    }

    private fun fmt(v: Double): String = ((v * 100.0).toLong() / 100.0).toString()
}
