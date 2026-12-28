package eva

import eva.hud.Area
import eva.hud.HudHost
import eva.hud.Icon
import eva.hud.Painter
import eva.hud.TextAlign
import eva.settings.Settings
import eva.sys.DemoSource
import eva.theme.Rgb
import kotlin.test.*

/** Records every draw call as text, so two frames can be compared. Cached pictures are recorded by key, as the app's painter caches them. */
private class RecordingPainter : Painter {
    val calls = mutableListOf<String>()
    private fun a(a: Area): String = a.x.toString() + "," + a.y.toString() + "," + a.w.toString() + "," + a.h.toString()
    private fun c(c: Rgb): String = c.r.toString() + "." + c.g.toString() + "." + c.b.toString() + "." + c.a.toString()
    override fun fillRect(a: Area, c: Rgb) { calls.add("R " + a(a) + " " + c(c)) }
    override fun strokeRect(a: Area, c: Rgb, width: Float) { calls.add("SR " + a(a) + " " + c(c) + " " + width.toString()) }
    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, c: Rgb, width: Float) {
        calls.add("L " + x1.toString() + "," + y1.toString() + "," + x2.toString() + "," + y2.toString() + " " + c(c) + " " + width.toString())
    }
    override fun fillPolygon(points: FloatArray, c: Rgb) {
        val sb = StringBuilder("P ")
        for (i in points.indices) {
            sb.append(points[i].toString())
            sb.append(',')
        }
        calls.add(sb.toString() + " " + c(c))
    }
    override fun strokeSegments(key: String, a: Area, backdrop: Rgb, c: Rgb, width: Float, build: () -> FloatArray) {
        calls.add("SEG " + key + " " + a(a) + " " + c(backdrop) + " " + c(c))
    }
    override fun layer(key: String, a: Area, build: (Painter) -> Unit) {
        calls.add("LAYER " + key + " " + a(a))
    }
    override fun strokeCircle(cx: Float, cy: Float, r: Float, c: Rgb, width: Float) { calls.add("SC " + cx.toString() + "," + cy.toString() + "," + r.toString() + " " + c(c)) }
    override fun fillCircle(cx: Float, cy: Float, r: Float, c: Rgb) { calls.add("C " + cx.toString() + "," + cy.toString() + "," + r.toString() + " " + c(c)) }
    override fun text(s: String, a: Area, size: Float, c: Rgb, align: TextAlign, bold: Boolean) {
        calls.add("T " + s + " " + a(a) + " " + size.toString() + " " + c(c) + " " + align.name + " " + bold.toString())
    }
    override fun fillIcon(icon: Icon, a: Area, c: Rgb) { calls.add("I " + icon.w.toString() + "x" + icon.h.toString() + " " + a(a) + " " + c(c)) }
    override fun pushClip(a: Area) { calls.add("CLIP " + a(a)) }
    override fun popClip() { calls.add("UNCLIP") }
}

private fun frameAt(host: HudHost): List<String> {
    val p = RecordingPainter()
    host.render(p, 1.0)
    return p.calls
}

/**
 * Moves the pointer along [path] one step at a time. Whenever the host says a move needs no frame,
 * the frame drawn there must be identical to the last one drawn (nothing on screen would differ).
 * Returns how many moves asked for a frame.
 */
private fun sweep(app: App, host: HudHost, path: List<Pair<Float, Float>>): Int {
    var shown = frameAt(host)
    var redraws = 0
    for ((x, y) in path) {
        val redraw = host.pointerMoved(x, y, true)
        val next = frameAt(host)
        if (redraw) {
            redraws++
        } else {
            assertEquals(shown, next, "a move to " + x.toString() + "," + y.toString() + " changed the picture but asked for no frame (" + app.mode.name + ")")
        }
        shown = next
    }
    // Leaving the window: a frame only when something showed the pointer.
    val leave = host.pointerMoved(-1f, -1f, false)
    val after = frameAt(host)
    if (!leave) assertEquals(shown, after, "leaving the window changed the picture but asked for no frame")
    return redraws
}

private fun line(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int): List<Pair<Float, Float>> {
    val out = mutableListOf<Pair<Float, Float>>()
    for (i in 0..steps) {
        val t = i.toFloat() / steps.toFloat()
        out.add(Pair(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t))
    }
    return out
}

private fun hostFor(app: App): HudHost {
    val host = HudHost(app)
    host.resize(1600f, 940f)
    host.render(RecordingPainter(), 1.0)
    return host
}

private fun monitorApp(): App {
    val app = App(Settings(), null, null, true)
    app.animate = false
    val src = DemoSource()
    repeat(20) { app.receive(src.sample()) }
    app.tick(0.0)
    return app
}

@Test
fun pointerMovesOverTheMonitorRedrawOnlyWhenThePictureChanges() {
    val app = monitorApp()
    val host = hostFor(app)
    // Down the process table (rows with a hover look, no tooltips), along a row, across the header buttons,
    // through the CPU history graph (it follows the pointer) and diagonally over everything.
    val down = sweep(app, host, line(300f, 540f, 300f, 930f, 390))
    assertTrue(down in 1..60, "one frame per row or so, not per move: " + down.toString())
    val along = sweep(app, host, line(20f, 700f, 1000f, 700f, 245))
    assertTrue(along < 60, "moving along one row: " + along.toString())
    // Moves of 4 px: frames are compared with the last drawn one, so a crossed edge is caught at any step size.
    val header = sweep(app, host, line(700f, 30f, 1590f, 30f, 222))
    val diag1 = sweep(app, host, line(10f, 10f, 1590f, 930f, 395))
    val diag2 = sweep(app, host, line(1590f, 10f, 10f, 930f, 395))
    println("monitor redraws: down " + down.toString() + "/391, along a row " + along.toString() + "/246, header " + header.toString() + "/223, diagonals " + diag1.toString() + "/396, " + diag2.toString() + "/396")
}

@Test
fun pointerMovesOverTheScanViewRedrawOnlyWhenThePictureChanges() {
    val app = App(Settings(), null, null, true)
    app.animate = false
    app.scan.frozenAt = 1.0
    app.openScan()
    app.tick(0.0)
    val host = hostFor(app)
    host.render(RecordingPainter(), 1.0)
    // Down the side list (a row lights its chip on the board), then across the board (chips have tooltips).
    val rows = sweep(app, host, line(1300f, 250f, 1300f, 700f, 450))
    assertTrue(rows in 1..120, "rows of the side list: " + rows.toString())
    val board = sweep(app, host, line(30f, 150f, 1150f, 900f, 280))
    val diag = sweep(app, host, line(1590f, 10f, 10f, 930f, 395))
    println("scan redraws: side list " + rows.toString() + "/451, board " + board.toString() + "/281, diagonal " + diag.toString() + "/396")
}

@Test
fun theSamePositionTwiceIsNoMove() {
    val app = monitorApp()
    val host = hostFor(app)
    host.pointerMoved(300f, 700f, true)
    assertFalse(host.pointerMoved(300f, 700f, true))
}

@Test
fun easedValuesSettleWithinTheBound() {
    val app = App(Settings(), null, null, true)
    val src = DemoSource()
    repeat(5) { app.receive(src.sample()) }
    // 30 frames a second after a sample: the values reach it within EASE_BOUND_S.
    var frames = 0
    var t = 0.0
    while (app.tick(1.0 / 30.0) && frames < 100) {
        frames++
        t += 1.0 / 30.0
    }
    assertTrue(t <= EASE_BOUND_S + 0.05, "settled after " + t.toString() + " s")
    assertEquals(app.snap.cpuTotal, app.cpuShown)
    assertEquals(app.snap.cores, app.coresShown)
    assertEquals(app.snap.mem.usedShare, app.memShown)
}

@Test
fun theWarningBlockDraws警告AsVectorArt() {
    val app = monitorApp()
    val calls = frameAt(hostFor(app))
    val icons = calls.filter { it.startsWith("I 2000.0x1000.0 ") }
    assertTrue(icons.isNotEmpty(), "the 警告 icon is drawn")
    assertTrue(calls.none { it.startsWith("T ") && it.contains("警") }, "never as text: the font has no CJK glyphs")
    // Whole pixels, twice as wide as tall.
    val box = icons[0].split(' ')[2].split(',').map { it.toFloat() }
    assertEquals(box[2], 2f * box[3])
    for (v in box) assertEquals(kotlin.math.floor(v.toDouble()), v.toDouble())
}
