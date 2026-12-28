package eva.hud

/*
 * Layout: a pure function from an element tree and the window box to a box per element.
 *
 * Main axis of a row / col: a child with `grow` shares the free space by weight (never below its
 * minW / minH); a child with `basis`, `w` / `h` or an intrinsic size (text, rows of texts) gets
 * that size; a child with neither grows with weight 1. Fixed sizes that do not fit are scaled down.
 * Leftover space (no growing child) is placed by `justify-*`. Cross axis: `items-stretch` (the
 * default) fills, except for an explicit size; the other `items-*` place the intrinsic size.
 * Every edge is rounded to a whole pixel, so 1 px wireframe lines stay crisp.
 */

/** Lays out [node] into [area] (the outer box, padding included). */
fun layout(node: Node, area: Area) {
    node.area = area
    val c = node.content
    when (node) {
        is FlexNode -> layoutFlex(node.children, c, node.horizontal, node.spec)
        is FlowNode -> {
            node.horizontal = c.w >= node.breakpoint
            layoutFlex(node.children, c, node.horizontal, node.spec)
        }
        is StackNode -> layoutStack(node.children, c, node.spec.items)
        is GridNode -> layoutGrid(node, c)
        is ListNode -> layoutList(node, c)
        is SplitNode -> layoutSplit(node, c)
        is TextNode -> {}
        is CanvasNode -> {}
    }
}

/** Lays out a whole screen: the nodes of the root block on top of each other. */
fun layoutRoot(nodes: List<Node>, area: Area): Node {
    val root = StackNode(Spec(), null, nodes)
    layout(root, area)
    return root
}

private fun explicit(n: Node, horizontal: Boolean): Float? = if (horizontal) n.spec.width else n.spec.height

private fun pads(n: Node, horizontal: Boolean): Float =
    if (horizontal) n.spec.padLeft + n.spec.padRight else n.spec.padTop + n.spec.padBottom

/**
 * The size [n] wants on an axis without being told, or null when it takes what it gets.
 * [cross] is the size on the other axis when known (-1 otherwise): a grid needs its width to
 * know its column count and so its height.
 */
fun intrinsic(n: Node, horizontal: Boolean, cross: Float = -1f): Float? {
    val e = explicit(n, horizontal)
    if (e != null) return e
    val innerCross = if (cross < 0f) -1f else maxF(0f, cross - pads(n, !horizontal))
    return when (n) {
        is TextNode -> pads(n, horizontal) + (if (horizontal) textWidth(n.text, n.spec.fontSize, n.spec.bold) else lineHeight(n.spec.fontSize))
        is FlexNode -> intrinsicFlex(n.children, n.horizontal, horizontal, n.spec.gap, innerCross)?.let { it + pads(n, horizontal) }
        is FlowNode -> null
        is GridNode -> if (horizontal || innerCross < 0f) null else gridHeight(n, innerCross)?.let { it + pads(n, false) }
        is StackNode -> {
            if (n.children.isEmpty()) return null
            var m = 0f
            for (ch in n.children) {
                val s = intrinsic(ch, horizontal, innerCross) ?: return null
                m = maxF(m, s)
            }
            m + pads(n, horizontal)
        }
        else -> null
    }
}

private fun intrinsicFlex(children: List<Node>, flexHorizontal: Boolean, axisHorizontal: Boolean, gap: Float, cross: Float): Float? {
    if (children.isEmpty()) return null
    if (flexHorizontal == axisHorizontal) {
        var sum = gap * (children.size - 1)
        for (ch in children) {
            if (ch.spec.grow != null) return null
            sum += ch.spec.basis ?: intrinsic(ch, axisHorizontal, cross) ?: return null
        }
        return sum
    }
    var m = 0f
    for (ch in children) {
        val s = intrinsic(ch, axisHorizontal, -1f) ?: return null
        m = maxF(m, s)
    }
    return m
}

/** Cell placement of a grid [width] px wide: row, column and span per child, and the column count. */
class GridPlan(val columns: Int, val row: IntArray, val col: IntArray, val span: IntArray, val rows: Int)

fun planGrid(node: GridNode, width: Float): GridPlan {
    val resolved = node.spec.cols?.resolve(width) ?: 1
    val cols = if (resolved < 1) 1 else resolved
    val n = node.children.size
    val rowOf = IntArray(n)
    val colOf = IntArray(n)
    val spanOf = IntArray(n)
    var r = 0
    var col = 0
    for (i in 0 until n) {
        val span = minOf(node.children[i].spec.colSpan, cols)
        // A span never wraps past the end of a row.
        if (col + span > cols) {
            r++
            col = 0
        }
        rowOf[i] = r
        colOf[i] = col
        spanOf[i] = span
        col += span
    }
    return GridPlan(cols, rowOf, colOf, spanOf, if (n == 0) 0 else r + 1)
}

/** The height of a grid whose rows all have intrinsic heights, or null. */
private fun gridHeight(node: GridNode, width: Float): Float? {
    if (node.children.isEmpty()) return null
    val plan = planGrid(node, width)
    val rowH = FloatArray(plan.rows)
    val cellW = (width - node.spec.gap * (plan.columns - 1)) / plan.columns
    for (i in node.children.indices) {
        val h = intrinsic(node.children[i], false, cellW * plan.span[i]) ?: return null
        rowH[plan.row[i]] = maxF(rowH[plan.row[i]], h)
    }
    var sum = node.spec.gap * (plan.rows - 1)
    for (h in rowH) sum += h
    return sum
}

/** Main-axis sizes of [children] in [avail] px (gaps already taken off). Visible for tests. */
fun distribute(children: List<Node>, avail: Float, horizontal: Boolean, cross: Float = -1f): FloatArray {
    val n = children.size
    val sizes = FloatArray(n)
    val weight = FloatArray(n)
    var fixedSum = 0f
    for (i in 0 until n) {
        val ch = children[i]
        val g = ch.spec.grow
        if (g != null) {
            weight[i] = if (g > 0f) g else 0f
            continue
        }
        val fixed = ch.spec.basis ?: intrinsic(ch, horizontal, cross)
        if (fixed != null) {
            sizes[i] = maxF(0f, fixed)
            fixedSum += sizes[i]
        } else {
            weight[i] = 1f
        }
    }
    val space = maxF(0f, avail)
    if (fixedSum > space) {
        // Fixed sizes do not fit: scale them down, growing children get nothing.
        val k = if (fixedSum > 0f) space / fixedSum else 0f
        for (i in 0 until n) sizes[i] = if (weight[i] > 0f) 0f else sizes[i] * k
        return sizes
    }
    var free = space - fixedSum
    val resolved = BooleanArray(n)
    for (i in 0 until n) if (weight[i] == 0f && children[i].spec.grow == null) resolved[i] = true
    // Children that would fall below their minimum get it and leave the pool; repeat. At most n rounds.
    var round = 0
    while (round <= n) {
        round++
        var total = 0f
        for (i in 0 until n) if (!resolved[i]) total += weight[i]
        var changed = false
        for (i in 0 until n) {
            if (resolved[i]) continue
            val share = if (total > 0f) free * weight[i] / total else 0f
            val min = if (horizontal) children[i].spec.minWidth else children[i].spec.minHeight
            if (share < min) {
                sizes[i] = minF(min, maxF(0f, free))
                free -= sizes[i]
                resolved[i] = true
                changed = true
            }
        }
        if (!changed) {
            for (i in 0 until n) {
                if (resolved[i]) continue
                sizes[i] = if (total > 0f) free * weight[i] / total else 0f
            }
            break
        }
    }
    return sizes
}

private fun layoutFlex(children: List<Node>, c: Area, horizontal: Boolean, spec: Spec) {
    val n = children.size
    if (n == 0) return
    val main = if (horizontal) c.w else c.h
    val cross = if (horizontal) c.h else c.w
    var gap = spec.gap
    val sizes = distribute(children, main - gap * (n - 1), horizontal, cross)
    var used = gap * (n - 1)
    var growing = false
    for (i in 0 until n) {
        used += sizes[i]
        if (children[i].spec.grow != null) growing = true
    }
    val leftover = if (growing) 0f else maxF(0f, main - used)
    var pos = 0f
    when (spec.justify) {
        ALIGN_CENTER -> pos = leftover / 2f
        ALIGN_END -> pos = leftover
        ALIGN_BETWEEN -> if (n > 1) gap += leftover / (n - 1) else pos = leftover / 2f
        ALIGN_EVENLY -> {
            val extra = leftover / (n + 1)
            gap += extra
            pos = extra
        }
        else -> {}
    }
    val start = if (horizontal) c.x else c.y
    val crossStart = if (horizontal) c.y else c.x
    for (i in 0 until n) {
        val ch = children[i]
        val a = roundF(start + pos)
        val b = roundF(start + pos + sizes[i])
        pos += sizes[i] + gap
        val ex = explicit(ch, !horizontal)
        var cs = cross
        var co = 0f
        if (ex != null) {
            cs = minF(ex, cross)
            co = placeCross(spec.items, cross - cs)
        } else if (spec.items != ALIGN_STRETCH) {
            val ins = intrinsic(ch, !horizontal)
            if (ins != null) {
                cs = minF(ins, cross)
                co = placeCross(spec.items, cross - cs)
            }
        }
        val c0 = roundF(crossStart + co)
        val c1 = roundF(crossStart + co + cs)
        val box = if (horizontal) Area(a, c0, b - a, c1 - c0) else Area(c0, a, c1 - c0, b - a)
        layout(ch, box)
    }
}

private fun placeCross(items: Int, slack: Float): Float = when (items) {
    ALIGN_CENTER -> slack / 2f
    ALIGN_END -> slack
    else -> 0f
}

private fun layoutStack(children: List<Node>, c: Area, items: Int) {
    for (ch in children) {
        var w = c.w
        var h = c.h
        val ew = ch.spec.width ?: (if (items != ALIGN_STRETCH) intrinsic(ch, true) else null)
        val eh = ch.spec.height ?: (if (items != ALIGN_STRETCH) intrinsic(ch, false) else null)
        if (ew != null) w = minF(ew, c.w)
        if (eh != null) h = minF(eh, c.h)
        val x = c.x + placeCross(items, c.w - w)
        val y = c.y + placeCross(items, c.h - h)
        layout(ch, Area(x, y, w, h).snapped())
    }
}

private fun layoutGrid(node: GridNode, c: Area) {
    val children = node.children
    val plan = planGrid(node, c.w)
    node.columns = plan.columns
    if (children.isEmpty()) return
    val gap = node.spec.gap
    val cellW = (c.w - gap * (plan.columns - 1)) / plan.columns
    val rows = plan.rows
    val known = FloatArray(rows)
    val hasKnown = BooleanArray(rows)
    for (i in children.indices) {
        val ih = intrinsic(children[i], false, cellW * plan.span[i]) ?: continue
        val row = plan.row[i]
        known[row] = maxF(known[row], ih)
        hasKnown[row] = true
    }
    // Rows of unknown height share what the others leave.
    var fixed = gap * (rows - 1)
    var open = 0
    for (k in 0 until rows) if (hasKnown[k]) fixed += known[k] else open++
    val share = if (open > 0) maxF(0f, (c.h - fixed) / open) else 0f
    val rowY = FloatArray(rows)
    var y = c.y
    for (k in 0 until rows) {
        rowY[k] = y
        if (!hasKnown[k]) known[k] = share
        y += known[k] + gap
    }
    for (i in children.indices) {
        val x = c.x + plan.col[i] * (cellW + gap)
        val w = cellW * plan.span[i] + gap * (plan.span[i] - 1)
        layout(children[i], Area(x, rowY[plan.row[i]], w, known[plan.row[i]]).snapped())
    }
}

private fun layoutList(node: ListNode, c: Area) {
    val visible = if (node.rowHeight > 0f) (c.h / node.rowHeight).toInt() else 0
    node.visible = if (visible < 0) 0 else visible
    node.onVisible?.invoke(node.visible)
    val maxFirst = maxOf(0, node.count - node.visible)
    val first = minOf(maxOf(0, node.first), maxFirst)
    val end = minOf(node.count, first + node.visible)
    val rows = mutableListOf<Node>()
    for (i in first until end) {
        val u = Ui()
        node.build(u, i)
        val row = single(u.nodes)
        layout(row, Area(c.x, c.y + (i - first) * node.rowHeight, c.w, node.rowHeight).snapped())
        rows.add(row)
    }
    node.rows = rows
}

private fun layoutSplit(node: SplitNode, c: Area) {
    val total = if (node.horizontal) c.w else c.h
    val avail = maxF(0f, total - SPLIT_GAP)
    var first = avail * clampF(node.ratio, 0f, 1f)
    if (avail >= node.minFirst + node.minSecond) {
        first = clampF(first, node.minFirst, avail - node.minSecond)
    }
    first = roundF(first)
    if (node.horizontal) {
        layout(node.first, Area(c.x, c.y, first, c.h))
        node.divider = Area(c.x + first, c.y, SPLIT_GAP, c.h)
        layout(node.second, Area(c.x + first + SPLIT_GAP, c.y, avail - first, c.h))
    } else {
        layout(node.first, Area(c.x, c.y, c.w, first))
        node.divider = Area(c.x, c.y + first, c.w, SPLIT_GAP)
        layout(node.second, Area(c.x, c.y + first + SPLIT_GAP, c.w, avail - first))
    }
}

/** The ratio a split gets when its divider is dragged to ([x], [y]). */
fun splitRatioAt(node: SplitNode, x: Float, y: Float): Float {
    val c = node.content
    val total = if (node.horizontal) c.w else c.h
    val avail = total - SPLIT_GAP
    if (avail <= 0f) return node.ratio
    val pos = (if (node.horizontal) x - c.x else y - c.y) - SPLIT_GAP / 2f
    var first = pos
    if (avail >= node.minFirst + node.minSecond) first = clampF(first, node.minFirst, avail - node.minSecond)
    return clampF(first / avail, 0.05f, 0.95f)
}

const val SPLIT_GAP = 8f
