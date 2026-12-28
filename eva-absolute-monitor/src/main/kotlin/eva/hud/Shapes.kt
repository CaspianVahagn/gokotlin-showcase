package eva.hud

import eva.theme.Rgb

/*
 * HUD primitives in the wireframe style of the reference images: thin strokes, few fills.
 * The point generators are pure (tested); the Painter extensions draw them.
 */

/** A rectangle with every corner cut at 45° by [cut] (clamped to half the shorter side). */
fun chamferPoints(a: Area, cut: Float): FloatArray {
    val c = minF(cut, minF(a.w, a.h) / 2f)
    return floatArrayOf(
        a.x + c, a.y,
        a.right - c, a.y,
        a.right, a.y + c,
        a.right, a.bottom - c,
        a.right - c, a.bottom,
        a.x + c, a.bottom,
        a.x, a.bottom - c,
        a.x, a.y + c,
    )
}

/** A parallelogram in [a] whose top edge is shifted right by [skew] against the bottom edge (a tilted bar). */
fun parallelogramPoints(a: Area, skew: Float): FloatArray {
    val s = minF(skew, a.w)
    return floatArrayOf(
        a.x + s, a.y,
        a.right, a.y,
        a.right - s, a.bottom,
        a.x, a.bottom,
    )
}

/** A hexagon with corner radius [r]; [pointy] puts a corner at the top, otherwise a flat edge. */
fun hexPoints(cx: Float, cy: Float, r: Float, pointy: Boolean): FloatArray {
    val pts = FloatArray(12)
    for (i in 0 until 6) {
        val deg = 60.0 * i + (if (pointy) 30.0 else 0.0)
        val rad = deg * kotlin.math.PI / 180.0
        pts[2 * i] = cx + (r * kotlin.math.cos(rad)).toFloat()
        pts[2 * i + 1] = cy + (r * kotlin.math.sin(rad)).toFloat()
    }
    return pts
}

/** Centres of a hexagonal cluster of [n] cells of radius [r] (flat-top), ring by ring around ([cx], [cy]). */
fun hexClusterCenters(n: Int, cx: Float, cy: Float, r: Float): FloatArray {
    val out = FloatArray(2 * n)
    if (n == 0) return out
    val dx = 1.5f * r
    val dy = SQRT3 * r
    out[0] = cx
    out[1] = cy
    var k = 1
    var ring = 1
    // Axial directions (q, r) of flat-top hexes; each ring starts at direction 4 scaled by the ring.
    val dirQ = intArrayOf(1, 1, 0, -1, -1, 0)
    val dirR = intArrayOf(0, -1, -1, 0, 1, 1)
    while (k < n) {
        var q = -ring
        var rr = ring
        for (side in 0 until 6) {
            for (step in 0 until ring) {
                if (k >= n) break
                out[2 * k] = cx + dx * q
                out[2 * k + 1] = cy + dy * (rr + q / 2f)
                k++
                q += dirQ[side]
                rr += dirR[side]
            }
        }
        ring++
    }
    return out
}

/** How many rings a cluster of [n] cells needs (1 cell: 0 rings). */
fun hexRings(n: Int): Int {
    var rings = 0
    var cap = 1
    while (cap < n) {
        rings++
        cap += 6 * rings
    }
    return rings
}

const val SQRT3 = 1.7320508f

fun Painter.cornerBrackets(a: Area, arm: Float, c: Rgb, width: Float) {
    val l = a.x + 0.5f
    val t = a.y + 0.5f
    val r = a.right - 0.5f
    val b = a.bottom - 0.5f
    line(l, t, l + arm, t, c, width)
    line(l, t, l, t + arm, c, width)
    line(r, t, r - arm, t, c, width)
    line(r, t, r, t + arm, c, width)
    line(l, b, l + arm, b, c, width)
    line(l, b, l, b - arm, c, width)
    line(r, b, r - arm, b, c, width)
    line(r, b, r, b - arm, c, width)
}

fun Painter.hexagon(cx: Float, cy: Float, r: Float, fill: Rgb?, stroke: Rgb?, width: Float, pointy: Boolean) {
    val pts = hexPoints(cx, cy, r, pointy)
    if (fill != null) fillPolygon(pts, fill)
    if (stroke != null) strokePolygon(pts, stroke, width)
}

/** A faint honeycomb over [a] (the background of the overview reference): one cached picture, shared edges once. */
fun Painter.hexGrid(a: Area, r: Float, backdrop: Rgb, c: Rgb) {
    strokeSegments("hex|" + a.w.toString() + "x" + a.h.toString() + "|" + r.toString(), a, backdrop, c, 1f) { hexGridSegments(a, r) }
}

/** The edges of the honeycomb (x1, y1, x2, y2 each); an edge shared by two cells appears once. */
fun hexGridSegments(a: Area, r: Float): FloatArray {
    val dx = 1.5f * r
    val dy = SQRT3 * r
    val seen = HashSet<Long>()
    val out = ArrayList<Float>()
    var col = 0
    var x = a.x
    while (x < a.right + r) {
        var y = a.y + (if (col % 2 == 1) dy / 2f else 0f)
        while (y < a.bottom + r) {
            val pts = hexPoints(x, y, r, false)
            for (i in 0 until 6) {
                val j = (i + 1) % 6
                val k1 = edgeKey(pts[2 * i], pts[2 * i + 1])
                val k2 = edgeKey(pts[2 * j], pts[2 * j + 1])
                val key = if (k1 < k2) k1 * 1000003L + k2 else k2 * 1000003L + k1
                if (seen.add(key)) {
                    out.add(pts[2 * i])
                    out.add(pts[2 * i + 1])
                    out.add(pts[2 * j])
                    out.add(pts[2 * j + 1])
                }
            }
            y += dy
        }
        x += dx
        col++
    }
    return out.toFloatArray()
}

private fun edgeKey(x: Float, y: Float): Long = (roundF(x * 4f).toLong() + 100000L) * 200003L + (roundF(y * 4f).toLong() + 100000L)

/** A square grid of [step] px (the reactor-core reference). */
fun Painter.squareGrid(a: Area, step: Float, c: Rgb) {
    var x = a.x + 0.5f
    while (x < a.right) {
        line(x, a.y, x, a.bottom, c, 1f)
        x += step
    }
    var y = a.y + 0.5f
    while (y < a.bottom) {
        line(a.x, y, a.right, y, c, 1f)
        y += step
    }
}

/** Dots at every [step] px. */
fun Painter.dotGrid(a: Area, step: Float, c: Rgb) {
    var y = a.y + step / 2f
    while (y < a.bottom) {
        var x = a.x + step / 2f
        while (x < a.right) {
            fillRect(Area(roundF(x), roundF(y), 1f, 1f), c)
            x += step
        }
        y += step
    }
}

/** Dashed horizontal and vertical lines dividing [a] into [cols] x [rows] (a plot grid). */
fun Painter.dottedPlotGrid(a: Area, cols: Int, rows: Int, c: Rgb) {
    for (i in 1 until cols) {
        val x = roundF(a.x + a.w * i / cols) + 0.5f
        var y = a.y
        while (y < a.bottom) {
            line(x, y, x, minF(y + 2f, a.bottom), c, 1f)
            y += 5f
        }
    }
    for (j in 1 until rows) {
        val y = roundF(a.y + a.h * j / rows) + 0.5f
        var x = a.x
        while (x < a.right) {
            line(x, y, minF(x + 2f, a.right), y, c, 1f)
            x += 5f
        }
    }
}

/** A filled tilted bar with an accent slash at its leading end (the RAM-monitor reference). */
fun Painter.tiltedBar(a: Area, skew: Float, fill: Rgb, slash: Rgb) {
    val slashW = minF(a.w * 0.12f, a.h * 0.9f)
    fillPolygon(parallelogramPoints(Area(a.x, a.y, slashW, a.h), skew), slash)
    fillPolygon(parallelogramPoints(Area(a.x + slashW + 2f, a.y, a.w - slashW - 2f, a.h), skew), fill)
}

/** Concentric rings around ([cx], [cy]) every [step] px out to [maxR]. */
fun Painter.rings(cx: Float, cy: Float, step: Float, maxR: Float, c: Rgb) {
    var r = step
    while (r <= maxR) {
        strokeCircle(cx, cy, r, c, 1f)
        r += step
    }
}

/** Chevrons `>>>` pointing right (or left) in [a], [n] of them. */
fun Painter.chevrons(a: Area, n: Int, c: Rgb, right: Boolean) {
    if (n <= 0) return
    val step = a.w / n
    val th = minF(step * 0.45f, a.h * 0.35f)
    for (i in 0 until n) {
        val x0 = a.x + i * step
        val tip = if (right) x0 + step - 2f else x0 + 2f
        val back = if (right) x0 + 2f else x0 + step - 2f
        val d = if (right) th else -th
        fillPolygon(
            floatArrayOf(back, a.y, back + d, a.y, tip, a.cy, back + d, a.bottom, back, a.bottom, tip - d, a.cy),
            c,
        )
    }
}

/** Horizontal tilted stripes (the red / mint chevron blocks of the overview reference). */
fun Painter.stripes(a: Area, n: Int, c: Rgb, skew: Float) {
    if (n <= 0) return
    val gap = 3f
    val sh = (a.h - gap * (n - 1)) / n
    for (i in 0 until n) {
        fillPolygon(parallelogramPoints(Area(a.x, a.y + i * (sh + gap), a.w, sh), skew), c)
    }
}

/** A polyline of [values] (0..1) across [a], newest at the right. */
fun Painter.polyline(a: Area, values: DoubleArray, count: Int, c: Rgb, width: Float) {
    if (count < 2) return
    val step = a.w / (count - 1)
    var px = a.x
    var py = a.bottom - (clampD(values[0], 0.0, 1.0) * a.h).toFloat()
    for (i in 1 until count) {
        val x = a.x + i * step
        val y = a.bottom - (clampD(values[i], 0.0, 1.0) * a.h).toFloat()
        line(px, py, x, y, c, width)
        px = x
        py = y
    }
}
