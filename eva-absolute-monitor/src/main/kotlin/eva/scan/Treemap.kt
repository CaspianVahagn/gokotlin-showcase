package eva.scan

import eva.hud.Area

/**
 * Squarified treemap (Bruls, Huizing, van Wijk 2000): [values] (positive, largest first) become
 * rectangles of [a] whose areas are proportional to them, in the same order, and that tile [a]
 * without overlap. Rows are laid along the shorter side and grow while the worst aspect ratio of
 * the row improves. A value <= 0 gets an empty rectangle.
 */
fun squarify(values: DoubleArray, a: Area): List<Area> {
    val n = values.size
    val out = ArrayList<Area>()
    for (i in 0 until n) out.add(Area(a.x, a.y, 0f, 0f))
    var total = 0.0
    for (v in values.indices) if (values[v] > 0.0) total += values[v]
    if (total <= 0.0 || a.w <= 0f || a.h <= 0f) return out
    val scale = a.w.toDouble() * a.h.toDouble() / total
    val areas = DoubleArray(n)
    for (i in 0 until n) areas[i] = if (values[i] > 0.0) values[i] * scale else 0.0
    var x = a.x.toDouble()
    var y = a.y.toDouble()
    var w = a.w.toDouble()
    var h = a.h.toDouble()
    var i = 0
    while (i < n && areas[i] <= 0.0) i++
    while (i < n) {
        val side = if (w < h) w else h
        var end = i + 1
        var sum = areas[i]
        var worst = worstRatio(areas, i, end, sum, side)
        while (end < n && areas[end] > 0.0) {
            val s2 = sum + areas[end]
            val w2 = worstRatio(areas, i, end + 1, s2, side)
            if (w2 > worst) break
            worst = w2
            sum = s2
            end++
        }
        val last = end >= n || areas[end] <= 0.0
        if (w >= h) {
            // A column at the left, as wide as the row's area needs (all of what is left for the last row).
            val colW = if (last) w else sum / h
            var cy = y
            for (k in i until end) {
                val ch = if (k == end - 1) y + h - cy else areas[k] / colW
                out[k] = Area(x.toFloat(), cy.toFloat(), colW.toFloat(), ch.toFloat())
                cy += ch
            }
            x += colW
            w -= colW
        } else {
            val rowH = if (last) h else sum / w
            var cx = x
            for (k in i until end) {
                val cw = if (k == end - 1) x + w - cx else areas[k] / rowH
                out[k] = Area(cx.toFloat(), y.toFloat(), cw.toFloat(), rowH.toFloat())
                cx += cw
            }
            y += rowH
            h -= rowH
        }
        i = end
        while (i < n && areas[i] <= 0.0) i++
        if (w <= 0.0 || h <= 0.0) break
    }
    return out
}

/** The worst aspect ratio of the row areas[from until to] (sum [sum]) laid along a side of length [side]. */
private fun worstRatio(areas: DoubleArray, from: Int, to: Int, sum: Double, side: Double): Double {
    var mx = 0.0
    var mn = Double.MAX_VALUE
    for (k in from until to) {
        if (areas[k] > mx) mx = areas[k]
        if (areas[k] < mn) mn = areas[k]
    }
    val s2 = side * side
    val sum2 = sum * sum
    val a = s2 * mx / sum2
    val b = sum2 / (s2 * mn)
    return if (a > b) a else b
}
