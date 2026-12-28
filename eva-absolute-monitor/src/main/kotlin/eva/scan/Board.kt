package eva.scan

import eva.hud.Area
import eva.hud.maxF
import eva.hud.minF
import eva.hud.roundF

/*
 * The schematic board of one directory level: a CPU (the directory) on the left, a vertical bus
 * beside it, and one IC package (chip) per subdirectory in a squarified treemap to the right, the
 * area of each package proportional to its size. Every package is joined to the bus by an
 * orthogonal trace that a small grid router lays through the channels between the packages.
 * Pure geometry: the drawing is in BoardDraw.kt, the tests in BoardTest.kt.
 */

enum class ChipKind { DIR, FILES, MISC }

/** What a board shows for one entry of the level. */
class BoardEntry(
    val name: String,
    val bytes: Long,
    val kind: ChipKind,
    val node: ScanNode?,
    val rule: OffenderRule?,
    val stale: Boolean,
    val staleDays: Int,
    /** Entries in a MISC package, files in a FILES package. */
    val count: Int,
)

/** One package: its treemap [cell] and the [body] inside it (the cell minus the routing channel). */
class Chip(
    val entry: BoardEntry,
    val designator: String,
    /** Share of the level's total, 0..1. */
    val share: Double,
    val cell: Area,
    val body: Area,
)

/** A routed trace: axis-aligned polyline vertices x0, y0, x1, y1, ... from the package pin to the bus. */
class Trace(val chip: Int, val points: FloatArray) {
    val busY: Float get() = points[points.size - 1]
}

class BoardPlan(
    val area: Area,
    val cpu: Area,
    val busX: Float,
    val busTop: Float,
    val busBottom: Float,
    val field: Area,
    val chips: List<Chip>,
    val traces: List<Trace>,
) {
    /** The index of the chip whose body is at ([x], [y]), or -1. */
    fun chipAt(x: Float, y: Float): Int {
        for (i in chips.indices) if (chips[i].body.contains(x, y)) return i
        return -1
    }

    fun traceOf(chip: Int): Trace? = traces.firstOrNull { it.chip == chip }
}

/** At most this many packages; the rest is one MISC package. */
const val MAX_CHIPS = 30

/** A package smaller than this (px²) goes into MISC. */
const val MIN_CHIP_AREA = 3000f

/** Half the routing channel between two packages, px. */
const val CHANNEL = 10f

/** How far pins reach out of a package body, px. */
const val PIN_LEN = 3f

/** Router grid pitch, px. */
const val GRID = 5

/** The entries of a finished level: subdirectories, plus one FILES entry for the bytes not in them. */
fun levelEntries(node: ScanNode): List<BoardEntry> {
    val out = mutableListOf<BoardEntry>()
    for (c in node.children) out.add(BoardEntry(c.name, c.bytes, ChipKind.DIR, c, c.rule, c.stale, c.staleDays, 0))
    val loose = node.looseBytes
    if (node.files > 0 && loose > 0L) out.add(BoardEntry("[files]", loose, ChipKind.FILES, null, null, false, 0, node.files))
    return out
}

/**
 * Plans the board for [entries] in [area]; [total] is the level's size (for the shares).
 * Entries are sorted largest first (ties by name); the smallest ones become one MISC package.
 * [route] false skips the router (no traces).
 */
fun planBoard(entries: List<BoardEntry>, total: Long, area: Area, route: Boolean = true): BoardPlan {
    val cpuW = roundF(maxF(120f, minF(190f, area.w * 0.14f)))
    val cpuH = roundF(maxF(90f, minF(area.h - 110f, cpuW * 1.7f)))
    val cpu = Area(area.x + 30f, roundF(area.cy - cpuH / 2f), cpuW, cpuH)
    val busX = cpu.right + 26f
    val busTop = area.y + 26f
    val busBottom = area.bottom - 34f
    val field = Area(busX + 18f, area.y + 22f, maxF(0f, area.right - 22f - (busX + 18f)), maxF(0f, area.h - 22f - 40f))

    val sorted = entries.filter { it.bytes > 0L }.toMutableList()
    sorted.sortWith(compareByDescending<BoardEntry> { it.bytes }.thenBy { it.name })
    var sum = 0L
    for (e in sorted) sum += e.bytes
    val fieldArea = field.w * field.h
    val keep = mutableListOf<BoardEntry>()
    var miscBytes = 0L
    var miscCount = 0
    for (e in sorted) {
        val px = if (sum <= 0L) 0f else (e.bytes.toDouble() / sum.toDouble() * fieldArea).toFloat()
        if (keep.size < MAX_CHIPS - 1 && px >= MIN_CHIP_AREA) {
            keep.add(e)
        } else {
            miscBytes += e.bytes
            miscCount++
        }
    }
    val chipsIn = keep.toMutableList()
    val values = mutableListOf<Double>()
    for (e in keep) values.add(e.bytes.toDouble())
    if (miscCount > 0) {
        chipsIn.add(BoardEntry("MISC", miscBytes, ChipKind.MISC, null, null, false, 0, miscCount))
        // The one package not to scale: MISC is at least big enough to read and to hover.
        val minShare = MIN_CHIP_AREA.toDouble() / maxF(1f, fieldArea).toDouble()
        values.add(maxOf(miscBytes.toDouble(), minShare * sum.toDouble() / maxOf(0.05, 1.0 - minShare)))
    }
    // squarify wants the values largest first: lay out a sorted copy, then map back.
    val order = values.indices.sortedWith(compareByDescending<Int> { values[it] }.thenBy { it })
    val sortedValues = DoubleArray(values.size)
    for (k in order.indices) sortedValues[k] = values[order[k]]
    val sortedCells = squarify(sortedValues, field)
    val cells = ArrayList<Area>()
    for (k in values.indices) cells.add(Area.ZERO)
    for (k in order.indices) cells[order[k]] = sortedCells[k]

    val chips = mutableListOf<Chip>()
    for (k in chipsIn.indices) {
        val cell = cells[k]
        val body = snapInset(cell, CHANNEL)
        val e = chipsIn[k]
        val share = if (total <= 0L) 0.0 else e.bytes.toDouble() / total.toDouble()
        val des = if (e.kind == ChipKind.MISC) "RN1" else if (e.kind == ChipKind.FILES) "J1" else "U" + (k + 1).toString()
        chips.add(Chip(e, des, share, cell, body))
    }
    val traces = if (route) routeTraces(chips, busX, busTop, busBottom, field) else emptyList()
    return BoardPlan(area, cpu, busX, busTop, busBottom, field, chips, traces)
}

/** [a] shrunk by [d] on every side and snapped to whole pixels (never negative). */
fun snapInset(a: Area, d: Float): Area {
    val x0 = roundF(a.x + d)
    val y0 = roundF(a.y + d)
    val x1 = roundF(a.right - d)
    val y1 = roundF(a.bottom - d)
    return Area(x0, y0, maxF(0f, x1 - x0), maxF(0f, y1 - y0))
}

// ---- router ------------------------------------------------------------------------------------

private const val DIRS = 4
private const val TURN_COST = 3
private const val SHARED_COST = 6
private const val BUCKETS = 16
private const val INF = Int.MAX_VALUE

/**
 * Routes one trace per package, largest first, from a pin on the package edge to the bus column.
 * The grid has a cell every [GRID] px from the bus to the right edge of [field]; a cell is blocked
 * when its centre lies on a package (body plus pins). Each route is a cheapest path (Dial's
 * algorithm over cell x heading): a step costs 1, a turn [TURN_COST], a cell that an earlier trace
 * uses [SHARED_COST], so traces turn rarely and run side by side instead of on top of each other.
 * A package with no free path (it cannot happen with the channel inset, but a tiny board might) gets none.
 */
fun routeTraces(chips: List<Chip>, busX: Float, busTop: Float, busBottom: Float, field: Area): List<Trace> {
    val ox = busX
    val oy = roundF(maxF(busTop, field.y - CHANNEL))
    val cols = ((field.right + CHANNEL - ox) / GRID).toInt() + 1
    val rows = ((minF(busBottom, field.bottom + CHANNEL) - oy) / GRID).toInt() + 1
    if (cols < 2 || rows < 2) return emptyList()
    val n = cols * rows
    val blocked = BooleanArray(n)
    val used = BooleanArray(n)
    for (c in chips) {
        val b = c.body
        if (b.isEmpty) continue
        val x0 = b.x - PIN_LEN - 1f
        val x1 = b.right + PIN_LEN + 1f
        val y0 = b.y - PIN_LEN - 1f
        val y1 = b.bottom + PIN_LEN + 1f
        val gx0 = maxOf(0, ceilDiv(x0 - ox))
        val gx1 = minOf(cols - 1, floorDiv(x1 - ox))
        val gy0 = maxOf(0, ceilDiv(y0 - oy))
        val gy1 = minOf(rows - 1, floorDiv(y1 - oy))
        for (gy in gy0..gy1) for (gx in gx0..gx1) blocked[gy * cols + gx] = true
    }
    val dist = IntArray(n * DIRS)
    val prev = IntArray(n * DIRS)
    val buckets = ArrayList<ArrayList<Int>>()
    for (k in 0 until BUCKETS) buckets.add(ArrayList())
    val order = chips.indices.sortedWith(compareByDescending<Int> { chips[it].entry.bytes }.thenBy { it })
    val out = mutableListOf<Trace>()
    for (ci in order) {
        val b = chips[ci].body
        if (b.w < 2f || b.h < 2f) continue
        for (k in dist.indices) dist[k] = INF
        for (bk in buckets) bk.clear()
        // Start states: just outside the pins at a few points of each side, heading away from the package.
        var queued = 0
        val starts = floatArrayOf(0.5f, 0.25f, 0.75f)
        for (f in starts) {
            queued += seed(dist, prev, buckets, blocked, cols, rows, ox, oy, b.x - PIN_LEN - 5f, b.y + b.h * f, 1, 0)
            queued += seed(dist, prev, buckets, blocked, cols, rows, ox, oy, b.x + b.w * f, b.y - PIN_LEN - 5f, 3, 3)
            queued += seed(dist, prev, buckets, blocked, cols, rows, ox, oy, b.x + b.w * f, b.bottom + PIN_LEN + 5f, 2, 3)
            queued += seed(dist, prev, buckets, blocked, cols, rows, ox, oy, b.right + PIN_LEN + 5f, b.y + b.h * f, 0, 8)
        }
        if (queued == 0) continue
        val goal = dial(dist, prev, buckets, blocked, used, cols, rows)
        if (goal < 0) continue
        // Walk back to the start: the cells of the path, bus end first.
        val cells = ArrayList<Int>()
        var s = goal
        while (s >= 0) {
            cells.add(s / DIRS)
            s = prev[s]
        }
        for (c in cells) used[c] = true
        out.add(Trace(ci, tracePoints(cells, chips[ci].body, cols, ox, oy)))
    }
    out.sortWith(compareBy<Trace> { it.chip })
    return out
}

private fun ceilDiv(v: Float): Int {
    val q = v / GRID
    val t = q.toInt()
    return if (t.toFloat() < q) t + 1 else t
}

private fun floorDiv(v: Float): Int {
    val q = v / GRID
    val t = q.toInt()
    return if (t.toFloat() > q) t - 1 else t
}

/** Queues the cell nearest ([x], [y]) heading [dir] at cost [cost] when it is free; returns 1 if queued. */
private fun seed(
    dist: IntArray, prev: IntArray, buckets: List<ArrayList<Int>>, blocked: BooleanArray,
    cols: Int, rows: Int, ox: Float, oy: Float, x: Float, y: Float, dir: Int, cost: Int,
): Int {
    val gx = roundF((x - ox) / GRID).toInt()
    val gy = roundF((y - oy) / GRID).toInt()
    if (gx < 0 || gy < 0 || gx >= cols || gy >= rows) return 0
    val c = gy * cols + gx
    if (blocked[c]) return 0
    val s = c * DIRS + dir
    if (dist[s] <= cost) return 0
    dist[s] = cost
    prev[s] = -1
    buckets[cost % BUCKETS].add(s)
    return 1
}

/** Dial's shortest path from the seeded states to any cell of column 0 (the bus); the goal state, or -1. */
private fun dial(dist: IntArray, prev: IntArray, buckets: List<ArrayList<Int>>, blocked: BooleanArray, used: BooleanArray, cols: Int, rows: Int): Int {
    val dx = intArrayOf(1, -1, 0, 0)
    val dy = intArrayOf(0, 0, 1, -1)
    var cur = 0
    var empty = 0
    while (empty < BUCKETS) {
        val bucket = buckets[cur % BUCKETS]
        if (bucket.isEmpty()) {
            empty++
            cur++
            continue
        }
        empty = 0
        val s = bucket.removeAt(bucket.size - 1)
        if (dist[s] != cur) continue
        val c = s / DIRS
        val d = s % DIRS
        val gx = c % cols
        if (gx == 0) return s
        val gy = c / cols
        for (nd in 0 until DIRS) {
            if (nd == (d xor 1)) continue
            val nx = gx + dx[nd]
            val ny = gy + dy[nd]
            if (nx < 0 || ny < 0 || nx >= cols || ny >= rows) continue
            val nc = ny * cols + nx
            if (blocked[nc]) continue
            val cost = cur + 1 + (if (nd != d) TURN_COST else 0) + (if (used[nc]) SHARED_COST else 0)
            val ns = nc * DIRS + nd
            if (cost < dist[ns]) {
                dist[ns] = cost
                prev[ns] = s
                buckets[cost % BUCKETS].add(ns)
            }
        }
    }
    return -1
}

/** The vertices of a path ([cells] from the bus back to the package), starting at the pin on the package edge. */
private fun tracePoints(cells: List<Int>, body: Area, cols: Int, ox: Float, oy: Float): FloatArray {
    val xs = ArrayList<Float>()
    val ys = ArrayList<Float>()
    // The pin: the first cell (next to the package) projected onto the package edge it faces.
    val first = cells[cells.size - 1]
    val fx = ox + (first % cols) * GRID
    val fy = oy + (first / cols) * GRID
    if (fx < body.x) {
        xs.add(body.x)
        ys.add(fy)
    } else if (fx > body.right) {
        xs.add(body.right)
        ys.add(fy)
    } else if (fy < body.y) {
        xs.add(fx)
        ys.add(body.y)
    } else {
        xs.add(fx)
        ys.add(body.bottom)
    }
    for (k in cells.indices) {
        val c = cells[cells.size - 1 - k]
        xs.add(ox + (c % cols) * GRID)
        ys.add(oy + (c / cols) * GRID)
    }
    // Keep the ends and the corners only.
    val pts = ArrayList<Float>()
    for (k in xs.indices) {
        if (k > 0 && k < xs.size - 1) {
            val sameX = xs[k - 1] == xs[k] && xs[k] == xs[k + 1]
            val sameY = ys[k - 1] == ys[k] && ys[k] == ys[k + 1]
            if (sameX || sameY) continue
        }
        pts.add(xs[k])
        pts.add(ys[k])
    }
    return pts.toFloatArray()
}
