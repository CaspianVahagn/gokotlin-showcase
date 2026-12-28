package eva.hud

import eva.sys.History
import eva.theme.Role
import eva.theme.Role.*
import eva.theme.color
import eva.theme.levelRole

/*
 * HUD elements: the vocabulary of the screens, written with the markup DSL (containers, text,
 * tokens) and canvas leaves for the custom-drawn parts. Each takes extra style tokens
 * (`vararg style`) after its own arguments.
 */

/** A titled panel with a chamfered frame. The title's `//` segments are drawn as in the references. */
fun Ui.panel(
    title: String,
    vararg style: Style,
    info: String = "",
    block: Ui.() -> Unit,
) {
    col(chamfer(12), bg(Background, 0.86), p(10), gap(8), *style) {
        canvas(h(18)) { panelTitle(this, title, info) }
        block()
    }
}

private fun panelTitle(d: Draw, title: String, info: String) {
    val a = d.area
    val c = d.colors
    val size = 11.5f
    d.p.fillPolygon(parallelogramPoints(Area(a.x, a.y + 4f, 14f, 10f), 5f), c.accent)
    var x = a.x + 20f
    val parts = title.split("//")
    for (i in parts.indices) {
        val part = parts[i].trim()
        if (i > 0) {
            d.p.text("//", Area(x, a.y, 24f, a.h), size, c.muted, TextAlign.LEFT, true)
            x += textWidth("// ", size, true)
        }
        val w = textWidth(part, size, true)
        d.p.text(part, Area(x, a.y, w + 4f, a.h), size, if (i == 0) c.accent else c.frame, TextAlign.LEFT, true)
        x += w + textWidth(" ", size, true)
    }
    // The info takes what the title leaves, never more: long values are cut with an ellipsis.
    val room = maxF(0f, a.right - x - 24f)
    val shown = fitText(info, room, 10.5f)
    val infoW = if (shown.isEmpty()) 0f else textWidth(shown, 10.5f) + 8f
    if (shown.isNotEmpty()) d.p.text(shown, Area(a.right - infoW, a.y, infoW, a.h), 10.5f, c.ok, TextAlign.RIGHT, false)
    val y = roundF(a.cy) + 0.5f
    val x0 = x + 6f
    val x1 = a.right - infoW - 8f
    if (x1 > x0 + 10f) {
        d.p.line(x0, y, x1, y, c.frame.alpha(0.45), 1f)
        d.p.fillRect(Area(x1 - 3f, y - 2f, 3f, 4f), c.frame)
    }
}

/** A chamfered outline button. Disabled: muted and not clickable. */
fun Ui.button(
    label: String,
    vararg style: Style,
    role: Role = Frame,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val r = if (enabled) role else Muted
    box(
        chamfer(6), border(r), h(26), cond(enabled, hover(bg(r, 0.22))), px(10), *style,
        onClick = if (enabled) onClick else null,
    ) {
        text(label, textCenter, textSm, bold, fg(r))
    }
}

/** A key/value readout: `» LABEL` in small muted caps, the value below. */
fun Ui.readout(label: String, value: String, vararg style: Style, role: Role = Ok, big: Boolean = false) {
    col(gap(1), *style) {
        text("» " + label, textXs, fg(Muted))
        text(value, if (big) textXl else textBase, fg(role), bold)
    }
}

/** A small boxed number with a caption (the "19" boxes of the overview reference). */
fun Ui.counter(value: String, caption: String, vararg style: Style, role: Role = Ok) {
    col(gap(2), items(ALIGN_CENTER), *style) {
        box(border(Frame), w(maxOf(44, value.length * 13 + 16)), h(28), px(4)) {
            text(value, textXl, textCenter, fg(role), bold)
        }
        text(caption, textXs, textCenter, fg(Muted))
    }
}

/** A labelled sparkline strip (`// USED GRAPH`). */
fun Ui.sparkline(label: String, history: History, role: Role, max: Double, vararg style: Style) {
    col(gap(2), *style) {
        text("// " + label, textXs, fg(Muted))
        canvas(h(22)) {
            val a = area
            p.strokeRect(a.inset(0.5f), colors.grid, 1f)
            val v = scaled(history, max)
            p.polyline(a.inset(2f), v, v.size, color(role), 1f)
        }
    }
}

/** One series of a [graph]. */
class Series(val name: String, val history: History, val role: Role)

/**
 * A plot with a dotted grid in a dark field: one polyline per series, auto-scaled to [max]
 * (or the largest value when [max] is 0). Hovering shows a cursor and the values under it.
 */
fun Ui.graph(
    series: List<Series>,
    vararg style: Style,
    max: Double = 0.0,
    format: (Double) -> String,
) {
    canvas(*style) {
        val a = area
        val c = colors
        p.fillRect(a, c.surface)
        p.dottedPlotGrid(a, 10, 4, c.grid.mix(c.frame, 0.25))
        p.strokeRect(a.inset(0.5f), c.frame.alpha(0.8), 1f)
        var top = max
        if (top <= 0.0) {
            for (s in series) top = maxOf(top, s.history.max())
            top = niceCeil(top)
        }
        val inner = a.inset(3f)
        for (s in series) {
            val v = scaled(s.history, top)
            p.polyline(inner, v, v.size, color(s.role), 1.5f)
        }
        p.text(format(top), Area(a.x + 4f, a.y + 2f, 120f, 12f), 9f, c.muted, TextAlign.LEFT, false)
        val f = frame
        if (f.hovered(a) && series.isNotEmpty()) {
            val n = series[0].history.capacity
            val i = indexAt(inner, n, f.pointerX(a))
            val x = inner.x + inner.w * i / maxOf(1, n - 1)
            p.line(roundF(x) + 0.5f, a.y + 1f, roundF(x) + 0.5f, a.bottom - 1f, c.accent.alpha(0.7), 1f)
        }
        zone(a, tooltip = {
            val n = if (series.isEmpty()) 1 else series[0].history.capacity
            val i = indexAt(inner, n, f.pointerX(a))
            val lines = mutableListOf("T-" + (n - 1 - i).toString() + " SAMPLES")
            for (s in series) lines.add(s.name + "  " + format(valueAt(s.history, i)))
            lines
        })
    }
}

/** The history index under x, 0 = oldest slot of the padded history. */
fun indexAt(a: Area, n: Int, x: Float): Int {
    if (n <= 1 || a.w <= 0f) return 0
    val t = clampF((x - a.x) / a.w, 0f, 1f)
    return roundF(t * (n - 1)).toInt()
}

/** The value of padded slot [i] (0 before the first sample). */
fun valueAt(h: History, i: Int): Double {
    val pad = h.capacity - h.size
    return if (i < pad) 0.0 else h[i - pad]
}

/** The history padded to capacity and divided by [max]. */
fun scaled(h: History, max: Double): DoubleArray {
    val v = h.padded()
    if (max > 0.0) for (i in v.indices) v[i] = v[i] / max
    return v
}

/** A round upper bound for an axis: 1, 2, 5 × 10^k (at least 1). */
fun niceCeil(v: Double): Double {
    if (v <= 1.0) return 1.0
    var base = 1.0
    while (base * 10.0 <= v) base *= 10.0
    for (m in listOf(1.0, 2.0, 5.0, 10.0)) if (base * m >= v) return base * m
    return base * 10.0
}

/** One cell of a [tiltedBars] matrix. */
class BarCell(val label: String, val role: Role, val tip: List<String>, val marker: String = "")

/**
 * A matrix of tilted bars, column-major from the bottom left (the RAM-monitor reference): each
 * bar has an accent slash at its leading end and its label on the left. As many rows as fit,
 * then as many columns as needed.
 */
fun Ui.tiltedBars(cells: List<BarCell>, vararg style: Style, barHeight: Int = 13) {
    canvas(*style) {
        val a = area
        if (cells.isEmpty()) return@canvas
        val bh = barHeight.toFloat()
        val gapY = 5f
        val rows = maxOf(1, ((a.h + gapY) / (bh + gapY)).toInt())
        val cols = (cells.size + rows - 1) / rows
        val colW = a.w / cols
        val labelW = textWidth("D000", 8.5f) + 4f
        for (i in cells.indices) {
            val col = i / rows
            val row = i % rows
            val x = a.x + col * colW
            val y = a.bottom - (row + 1) * (bh + gapY) + gapY
            val cell = cells[i]
            val barA = Area(x + labelW, y, colW - labelW - 12f, bh)
            val hov = hovered(barA)
            p.text(cell.label, Area(x, y, labelW, bh), 8.5f, if (hov) colors.accent else colors.muted, TextAlign.LEFT, false)
            val fill = color(cell.role).alpha(if (hov) 1.0 else 0.9)
            p.tiltedBar(barA, bh * 0.75f, if (cell.role == Danger) fill.mix(colors.background, 0.25) else fill, colors.accent)
            if (cell.marker.isNotEmpty()) {
                p.text("» " + cell.marker, barA.inset(bh, 0f, 4f, 0f), 8.5f, colors.warn, TextAlign.CENTER, true)
            }
            if (hov) p.strokePolygon(parallelogramPoints(barA.inset(-1f), bh * 0.75f), colors.text, 1f)
            val tip = cell.tip
            zone(barA, tooltip = { tip })
        }
    }
}

/**
 * The reactor core: concentric rings and a hexagonal cluster with one cell per core, coloured by
 * load (ok, warn, danger). The total load sits in a hexagon above the cluster.
 */
fun Ui.hexCluster(loads: List<Double>, total: Double, vararg style: Style, onCore: ((Int) -> Unit)? = null) {
    canvas(*style) {
        val a = area
        val c = colors
        val n = loads.size
        val rings = hexRings(maxOf(1, n))
        val span = (2 * rings + 1).toFloat()
        val r = clampF(minOf(a.w / (span * 1.55f), (a.h - 40f) / (span * SQRT3 + 1.6f * SQRT3)), 6f, 40f)
        val cx = a.cx
        val cy = a.cy + r * 0.9f
        val maxRing = maxF(a.w, a.h) * 0.75f
        p.rings(cx, cy, maxF(r * 1.6f, 18f), maxRing, c.frame.alpha(0.55))
        val centers = hexClusterCenters(n, cx, cy, r)
        for (i in 0 until n) {
            val x = centers[2 * i]
            val y = centers[2 * i + 1]
            val role = levelRole(loads[i])
            val hov = hovered(Area(x - r * 0.8f, y - r * 0.8f, r * 1.6f, r * 1.6f))
            p.hexagon(x, y, r - 0.5f, color(role).alpha(if (hov) 1.0 else 0.88), c.frame, 1.5f, false)
            if (r >= 13f) {
                p.text(idx2(i), Area(x - r, y - r * 0.55f, 2f * r, r * 0.6f), minF(10f, r * 0.55f), c.background, TextAlign.CENTER, true)
                p.text(pct0(loads[i]), Area(x - r, y - r * 0.05f, 2f * r, r * 0.6f), minF(9f, r * 0.5f), c.background, TextAlign.CENTER, false)
            }
            val core = i
            val load = loads[i]
            val click = onCore
            zone(
                Area(x - r * 0.8f, y - r * 0.8f, r * 1.6f, r * 1.6f),
                onClick = if (click == null) null else { -> click(core) },
                tooltip = { listOf("CORE " + idx2(core), "LOAD " + pct1(load), stateFor(load)) },
            )
        }
        // The total: a hexagon above the cluster, white-rimmed like the reference's yellow cell.
        val topY = cy - (rings + 1.15f) * SQRT3 * r
        val tr = r * 0.95f
        val totalRole = levelRole(total)
        p.hexagon(cx, topY, tr, color(totalRole), c.text, 2f, false)
        p.text(pct0(total), Area(cx - tr, topY - tr / 2f, 2f * tr, tr), minF(13f, tr * 0.6f), c.background, TextAlign.CENTER, true)
        zone(Area(cx - tr, topY - tr, 2f * tr, 2f * tr), tooltip = { listOf("SYNC RATE // TOTAL", pct1(total), stateFor(total)) })
    }
}

/** Per-core tiles in a grid whose column count follows its width (more columns when wide). */
fun Ui.coreTiles(loads: List<Double>, vararg style: Style, minCell: Int = 52) {
    grid(gridCols(autoFit(minCell)), gap(4), *style) {
        for (i in loads.indices) {
            val v = loads[i]
            val role = levelRole(v)
            col(h(32), bg(role, 0.9), border(Frame), py(2), tooltip = { listOf("CORE " + idx2(i), "LOAD " + pct1(v), stateFor(v)) }) {
                text(idx2(i), textSm, textCenter, fg(Background), bold)
                text(pct0(v), textSm, textCenter, fg(Background))
            }
        }
    }
}

/** A vertical segmented level meter: green at the bottom to red at the top, lit up to [value] (0..1). */
fun Ui.segmentMeter(value: Double, label: String, vararg style: Style, segments: Int = 16) {
    canvas(*style) {
        val a = area
        val c = colors
        val gap = 3f
        val labelH = 14f
        val sh = (a.h - labelH - gap * (segments - 1)) / segments
        val lit = (value * segments + 0.5).toInt()
        for (k in 0 until segments) {
            val t = k.toDouble() / (segments - 1)
            val col = if (t < 0.45) c.ok.mix(c.warn, t / 0.45) else if (t < 0.75) c.warn.mix(c.accent, (t - 0.45) / 0.3) else c.accent.mix(c.danger, (t - 0.75) / 0.25)
            val y = a.bottom - labelH - (k + 1) * sh - k * gap
            val seg = Area(a.x + 2f, y, a.w - 4f, sh)
            if (k < lit) p.fillRect(seg, col) else p.strokeRect(seg.inset(0.5f), col.alpha(0.35), 1f)
        }
        p.text(label, Area(a.x - 6f, a.bottom - labelH, a.w + 12f, labelH), 8.5f, c.muted, TextAlign.CENTER, false)
        zone(a, tooltip = { listOf(label, pct1(value)) })
    }
}

/** The alert block: 警告 in a striped red frame, blinking while [active]. */
fun Ui.warningBlock(active: Boolean, on: Boolean, vararg style: Style, detail: String = "") {
    canvas(*style) {
        val a = area
        val c = colors
        val col = if (active) c.danger else c.muted.alpha(0.6)
        p.strokeRect(a.inset(0.5f), col, 1.5f)
        p.stripes(Area(a.x + 4f, a.bottom - 10f, a.w - 8f, 6f), 1, col.alpha(0.5), 4f)
        // 警告 as vector art (one font, no CJK glyphs), as tall as the bold text it replaces was.
        val icon = keikoku()
        if (!active || on) p.fillIcon(icon, iconBox(icon, Area(a.x, a.y + 2f, a.w, a.h - 18f), minF(30f, a.h * 0.45f)), col)
        val sub = if (detail.isNotEmpty()) detail else if (active) "CPU > 90%" else "PATTERN: NOMINAL"
        p.text(sub, Area(a.x, a.bottom - 24f, a.w, 12f), 8.5f, if (active) c.danger else c.muted, TextAlign.CENTER, false)
        zone(a, tooltip = { listOf(if (active) "ALERT // CPU LOAD CRITICAL" else "NO ALERT", sub) })
    }
}

/** Decorative chevrons (`>>>`), red or mint like the overview reference. */
fun Ui.chevrons(n: Int, role: Role, vararg style: Style, right: Boolean = true) {
    canvas(*style) { p.chevrons(area, n, color(role), right) }
}

/** Decorative tilted stripes. */
fun Ui.stripes(n: Int, role: Role, vararg style: Style) {
    canvas(*style) { p.stripes(area, n, color(role), area.h / n * 0.9f) }
}

/** A thin horizontal rule in the frame colour. */
fun Ui.rule(vararg style: Style) {
    canvas(h(1), *style) { p.fillRect(area, colors.frame.alpha(0.45)) }
}

fun pct0(v: Double): String = eva.sys.fixed(v * 100.0, 0) + "%"

fun pct1(v: Double): String = eva.sys.fixed(v * 100.0, 1) + "%"

fun idx2(i: Int): String = eva.sys.idx2(i)

fun stateFor(v: Double): String = if (v >= 0.85) "STATE: CRITICAL" else if (v >= 0.6) "STATE: ELEVATED" else "STATE: NOMINAL"

/** Cross-axis placement token for elements that take an [ALIGN_START]-style constant. */
fun items(kind: Int): Style = ItemsToken(kind)

/** A tilted progress bar: an outlined parallelogram filled to [share] (0..1). */
fun Ui.tiltedMeter(share: Double, role: Role, vararg style: Style) {
    canvas(*style) {
        val a = area
        val skew = a.h * 0.8f
        val col = color(role)
        p.strokePolygon(parallelogramPoints(a.inset(0.5f), skew), col.alpha(0.45), 1f)
        val fw = (a.w - skew) * clampD(share, 0.0, 1.0).toFloat()
        if (fw > 0.5f) p.fillPolygon(parallelogramPoints(Area(a.x, a.y, fw + skew, a.h), skew), col)
    }
}
