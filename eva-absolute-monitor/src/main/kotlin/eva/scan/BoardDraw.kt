package eva.scan

import eva.hud.Area
import eva.hud.Painter
import eva.hud.TextAlign
import eva.hud.chamferPoints
import eva.hud.fitText
import eva.hud.maxF
import eva.hud.minF
import eva.hud.parallelogramPoints
import eva.hud.roundF
import eva.hud.strokePolygon
import eva.sys.formatBytes
import eva.theme.Palette
import eva.theme.Rgb
import kotlin.math.abs

/*
 * Drawing of a schematic board. Everything orthogonal is a filled rectangle on whole pixels (crisp,
 * and cheap on the GPU canvas, where every stroked line is a path of its own). The static
 * board is meant for Painter.layer (one cached picture per level); the hover highlight is drawn on
 * top each frame.
 */

/** The substrate colour of the board in [c]. */
fun boardColor(c: Palette): Rgb = c.surface.mix(c.background, 0.35)

private fun copper(c: Palette): Rgb = c.frame.mix(boardColor(c), 0.45)

/** A rectangle outline of [w] px from four fills. */
fun Painter.frameRect(a: Area, c: Rgb, w: Float) {
    if (a.isEmpty) return
    fillRect(Area(a.x, a.y, a.w, w), c)
    fillRect(Area(a.x, a.bottom - w, a.w, w), c)
    fillRect(Area(a.x, a.y + w, w, a.h - 2f * w), c)
    fillRect(Area(a.right - w, a.y + w, w, a.h - 2f * w), c)
}

/** A dashed outline: [on] px dashes, [off] px gaps. */
fun Painter.dashedRect(a: Area, c: Rgb, w: Float, on: Float, off: Float) {
    var x = a.x
    while (x < a.right) {
        val l = minF(on, a.right - x)
        fillRect(Area(x, a.y, l, w), c)
        fillRect(Area(x, a.bottom - w, l, w), c)
        x += on + off
    }
    var y = a.y
    while (y < a.bottom) {
        val l = minF(on, a.bottom - y)
        fillRect(Area(a.x, y, w, l), c)
        fillRect(Area(a.right - w, y, w, l), c)
        y += on + off
    }
}

/** Length of an axis-aligned polyline. */
fun pathLength(points: FloatArray): Float {
    var total = 0f
    for (i in 1 until points.size / 2) total += abs(points[2 * i] - points[2 * i - 2]) + abs(points[2 * i + 1] - points[2 * i - 1])
    return total
}

/** A trace of [width] px along axis-aligned [points], up to [upTo] (0..1) of its length from the start. */
fun Painter.trace(points: FloatArray, c: Rgb, width: Float, upTo: Float = 1f) {
    val n = points.size / 2
    if (n < 2) return
    var left = pathLength(points) * upTo
    val h = width / 2f
    for (i in 1 until n) {
        if (left <= 0f) return
        val x1 = points[2 * i - 2]
        val y1 = points[2 * i - 1]
        var x2 = points[2 * i]
        var y2 = points[2 * i + 1]
        val len = abs(x2 - x1) + abs(y2 - y1)
        if (len > left) {
            val t = left / len
            x2 = x1 + (x2 - x1) * t
            y2 = y1 + (y2 - y1) * t
        }
        left -= len
        val ax = minF(x1, x2)
        val ay = minF(y1, y2)
        fillRect(Area(roundF(ax - h), roundF(ay - h), roundF(abs(x2 - x1) + width), roundF(abs(y2 - y1) + width)), c)
    }
}

/** The board base: substrate, outline, mounting holes, fiducials, silkscreen, the bus. */
fun drawBoardBase(p: Painter, plan: BoardPlan, c: Palette, title: String, footer: String) {
    val a = plan.area
    val sub = boardColor(c)
    p.fillPolygon(chamferPoints(a, 16f), sub)
    p.strokePolygon(chamferPoints(Area(a.x + 0.5f, a.y + 0.5f, a.w - 1f, a.h - 1f), 16f), c.frame.alpha(0.8), 1f)
    p.strokePolygon(chamferPoints(Area(a.x + 5.5f, a.y + 5.5f, a.w - 11f, a.h - 11f), 12f), c.frame.alpha(0.22), 1f)
    // Mounting holes and fiducials.
    val holes = floatArrayOf(a.x + 16f, a.y + 16f, a.right - 16f, a.y + 16f, a.x + 16f, a.bottom - 16f, a.right - 16f, a.bottom - 16f)
    for (i in 0 until 4) {
        p.fillCircle(holes[2 * i], holes[2 * i + 1], 7f, copper(c))
        p.fillCircle(holes[2 * i], holes[2 * i + 1], 4f, c.background)
    }
    val fid = floatArrayOf(a.x + 38f, a.y + 14f, a.right - 38f, a.y + 14f, a.x + 38f, a.bottom - 14f)
    for (i in 0 until 3) {
        p.fillCircle(fid[2 * i], fid[2 * i + 1], 5.5f, sub.mix(c.background, 0.6))
        p.fillCircle(fid[2 * i], fid[2 * i + 1], 2.5f, c.accent.alpha(0.9))
    }
    // Silkscreen.
    val silk = c.text.alpha(0.55)
    p.text(fitText(title, a.w * 0.55f, 9f, true), Area(a.x + 56f, a.bottom - 24f, a.w * 0.55f, 12f), 9f, silk, TextAlign.LEFT, true)
    p.text(fitText(footer, a.w * 0.35f, 9f), Area(a.right - 56f - a.w * 0.35f, a.bottom - 24f, a.w * 0.35f, 12f), 9f, silk, TextAlign.RIGHT, false)
    p.text("DATA BUS", Area(plan.busX - 30f, plan.busTop - 14f, 60f, 10f), 8f, silk, TextAlign.CENTER, false)
    // The bus: three rails.
    val cu = copper(c)
    for (k in -1..1) p.fillRect(Area(plan.busX + k * 5f - 1f, plan.busTop, 2f, plan.busBottom - plan.busTop), if (k == 0) cu else cu.alpha(0.6))
    p.fillRect(Area(plan.busX - 7f, plan.busTop - 2f, 14f, 2f), cu)
    p.fillRect(Area(plan.busX - 7f, plan.busBottom, 14f, 2f), cu)
}

/** The CPU (the directory of this level) and its fan-out to the bus. */
fun drawCpu(p: Painter, plan: BoardPlan, c: Palette, name: String, lines: List<String>) {
    val b = plan.cpu
    val cu = copper(c)
    var y = b.y + 10f
    while (y < b.bottom - 8f) {
        p.fillRect(Area(b.right + PIN_LEN, roundF(y), plan.busX - 5f - (b.right + PIN_LEN), 2f), cu.alpha(0.8))
        p.fillCircle(plan.busX - 5f, roundF(y) + 1f, 2.5f, cu)
        y += 12f
    }
    pins(p, b, c.frame.alpha(0.75), true)
    p.fillRect(b, c.background.mix(c.frame, 0.08))
    p.frameRect(b, c.accent, 2f)
    p.frameRect(b.inset(6f), c.frame.alpha(0.35), 1f)
    p.fillCircle(b.x + 13f, b.y + 13f, 3f, c.accent)
    val inner = b.inset(12f)
    p.text("U0 // CPU", Area(inner.x + 10f, b.y + 7f, inner.w - 10f, 12f), 9f, c.muted, TextAlign.LEFT, false)
    var ty = inner.y + 14f
    p.text(fitText(name, inner.w, 13f, true), Area(inner.x, ty, inner.w, 18f), 13f, c.accent, TextAlign.CENTER, true)
    drawCpuLines(p, plan, c, lines)
}

/** The lines below the CPU's name (on their own where the CPU is a cached picture and they change). */
fun drawCpuLines(p: Painter, plan: BoardPlan, c: Palette, lines: List<String>) {
    val inner = plan.cpu.inset(12f)
    var ty = inner.y + 38f
    for (l in lines) {
        if (ty + 14f > inner.bottom) break
        p.text(fitText(l, inner.w, 10f), Area(inner.x, ty, inner.w, 14f), 10f, c.text, TextAlign.CENTER, false)
        ty += 16f
    }
}

/** Pin stubs around [b]: top and bottom only (DIP) unless [allSides] or the package is large enough for QFP. */
private fun pins(p: Painter, b: Area, col: Rgb, allSides: Boolean) {
    if (b.w < 12f || b.h < 10f) return
    val pitch = 8f
    val nx = ((b.w - 10f) / pitch).toInt()
    val x0 = b.x + (b.w - (nx - 1) * pitch) / 2f
    for (i in 0 until nx) {
        val x = roundF(x0 + i * pitch - 1.5f)
        p.fillRect(Area(x, b.y - PIN_LEN, 3f, PIN_LEN), col)
        p.fillRect(Area(x, b.bottom, 3f, PIN_LEN), col)
    }
    if (!allSides && minF(b.w, b.h) < 60f) return
    val ny = ((b.h - 10f) / pitch).toInt()
    val y0 = b.y + (b.h - (ny - 1) * pitch) / 2f
    for (i in 0 until ny) {
        val y = roundF(y0 + i * pitch - 1.5f)
        p.fillRect(Area(b.x - PIN_LEN, y, PIN_LEN, 3f), col)
        p.fillRect(Area(b.right, y, PIN_LEN, 3f), col)
    }
}

/** The colour of a chip's trace. */
fun traceColor(e: BoardEntry, c: Palette): Rgb =
    if (e.stale) c.danger.mix(boardColor(c), 0.35) else if (e.rule != null) c.warn.mix(boardColor(c), 0.4) else copper(c)

/** One trace with its pad at the package and, once complete, its via on the bus. */
fun drawTrace(p: Painter, t: Trace, col: Rgb, hole: Rgb, upTo: Float = 1f) {
    val pts = t.points
    p.trace(pts, col, 2f, upTo)
    p.fillRect(Area(roundF(pts[0]) - 2f, roundF(pts[1]) - 2f, 4f, 4f), col)
    if (upTo >= 1f) {
        val vx = pts[pts.size - 2]
        val vy = pts[pts.size - 1]
        p.fillCircle(vx, vy, 3.5f, col)
        p.fillCircle(vx, vy, 1.5f, hole)
    }
}

/** All traces of the plan. */
fun drawTraces(p: Painter, plan: BoardPlan, c: Palette) {
    for (t in plan.traces) drawTrace(p, t, traceColor(plan.chips[t.chip].entry, c), c.background)
}

/** One package: body, pins, pin-1 mark, silkscreen label, offender tag, stale hazard. [scanLine] < 1 draws the placement sweep of the loading board. */
fun drawChip(p: Painter, chip: Chip, c: Palette, scanLine: Float = 1f) {
    val b = chip.body
    if (b.w < 4f || b.h < 4f) return
    val e = chip.entry
    val offender = e.rule != null
    val edge = if (e.stale) c.danger else if (offender) c.warn else c.frame
    val body = c.background.mix(edge, if (offender || e.stale) 0.1 else 0.05)
    when (e.kind) {
        ChipKind.MISC -> {
            p.fillRect(b, body)
            p.dashedRect(b, c.muted, 1f, 5f, 4f)
            // Passives: a row of small resistors.
            var x = b.x + 8f
            val y = roundF(b.bottom - 12f)
            while (x + 16f < b.right - 6f && b.h > 50f) {
                p.fillRect(Area(x, y, 3f, 4f), c.muted)
                p.fillRect(Area(x + 3f, y - 1f, 8f, 6f), c.muted.alpha(0.6))
                p.fillRect(Area(x + 11f, y, 3f, 4f), c.muted)
                x += 20f
            }
        }
        ChipKind.FILES -> {
            p.fillRect(b, body)
            p.frameRect(b, c.info.alpha(0.8), 1f)
            // A connector: a double row of square pads.
            var x = b.x + 8f
            while (x + 6f < b.right - 6f && b.h > 56f) {
                p.fillRect(Area(x, b.bottom - 18f, 5f, 5f), c.info.alpha(0.7))
                p.fillRect(Area(x, b.bottom - 11f, 5f, 5f), c.info.alpha(0.7))
                x += 9f
            }
        }
        ChipKind.DIR -> {
            pins(p, b, c.frame.alpha(0.6), false)
            p.fillRect(b, body)
            if (e.stale) p.dashedRect(b, edge, 2f, 6f, 4f) else p.frameRect(b, edge.alpha(if (offender) 1.0 else 0.85), 1f)
            if (b.w >= 26f && b.h >= 22f) p.fillCircle(b.x + 6f, b.y + 6f, 2f, edge.alpha(0.8))
        }
    }
    if (scanLine >= 1f) {
        chipLabel(p, chip, c)
        return
    }
    // The sweep prints the silkscreen as it passes: the label shows above the line only.
    val lineY = roundF(b.y + b.h * scanLine)
    p.pushClip(Area(b.x - PIN_LEN - 2f, b.y - PIN_LEN - 2f, b.w + 2f * PIN_LEN + 4f, lineY - b.y + PIN_LEN + 2f))
    chipLabel(p, chip, c)
    p.popClip()
    p.fillRect(Area(b.x, lineY, b.w, 2f), c.ok.alpha(0.8))
}

/** The name a chip shows. */
fun chipName(e: BoardEntry): String = when (e.kind) {
    ChipKind.MISC -> "MISC // " + e.count.toString() + (if (e.count == 1) " PASSIVE" else " PASSIVES")
    ChipKind.FILES -> "FILES // " + e.count.toString()
    ChipKind.DIR -> e.name
}

private fun chipLabel(p: Painter, chip: Chip, c: Palette) {
    val b = chip.body
    val e = chip.entry
    if (b.w < 24f || b.h < 14f) return
    val inner = b.inset(5f, 3f, 5f, 3f)
    val big = b.h >= 110f && b.w >= 180f
    val nameSize = if (big) 16f else if (b.h >= 70f && b.w >= 120f) 12.5f else 10.5f
    val sizeSize = if (big) 12f else 9.5f
    val lineH = if (big) 20f else 13f
    val tag = e.rule
    val tagH = if ((tag != null || e.stale) && b.h >= 52f) 14f else 0f
    val size = formatBytes(e.bytes) + "  " + eva.sys.fixed(chip.share * 100.0, 1) + "%"
    val lines = if (b.h >= 46f + tagH) 3 else if (b.h >= 30f + tagH) 2 else 1
    var y = inner.y + maxF(0f, (inner.h - tagH - lines * lineH) / 2f)
    if (lines >= 3) {
        p.text(chip.designator, Area(inner.x, y, inner.w, lineH), if (big) 10f else 8.5f, c.muted, TextAlign.CENTER, false)
        y += lineH
    }
    p.text(fitText(chipName(e), inner.w, nameSize, true), Area(inner.x, y, inner.w, lineH), nameSize, c.text, TextAlign.CENTER, true)
    y += lineH
    if (lines >= 2) p.text(fitText(size, inner.w, sizeSize), Area(inner.x, y, inner.w, lineH), sizeSize, c.accent, TextAlign.CENTER, false)
    if (tagH > 0f) {
        val band = Area(b.x + 2f, b.bottom - tagH - 2f, b.w - 4f, tagH)
        val col = if (e.stale) c.danger else c.warn
        p.fillRect(band, col.alpha(0.85))
        val label = if (e.stale) "STALE " + e.staleDays.toString() + "D" + (if (tag != null) " // " + tag.tag else "") else tag!!.tag
        if (e.stale && band.w > 60f) {
            // Hazard stripes at the left of the band.
            var x = band.x + 2f
            for (k in 0 until 3) {
                p.fillPolygon(parallelogramPoints(Area(x, band.y + 2f, 8f, band.h - 4f), 4f), c.background)
                x += 10f
            }
            p.text(fitText(label, band.w - 38f, 8.5f, true), Area(band.x + 34f, band.y, band.w - 38f, band.h), 8.5f, c.background, TextAlign.LEFT, true)
        } else {
            p.text(fitText(label, band.w - 6f, 8.5f, true), band, 8.5f, c.background, TextAlign.CENTER, true)
        }
    }
}

/** The hover highlight of chip [i]: its outline and its trace in the accent colour. */
fun drawHighlight(p: Painter, plan: BoardPlan, i: Int, c: Palette) {
    val chip = plan.chips[i]
    val t = plan.traceOf(i)
    if (t != null) drawTrace(p, t, c.accent, c.background)
    p.frameRect(Area(chip.body.x - 3f, chip.body.y - 3f, chip.body.w + 6f, chip.body.h + 6f), c.accent, 2f)
}
