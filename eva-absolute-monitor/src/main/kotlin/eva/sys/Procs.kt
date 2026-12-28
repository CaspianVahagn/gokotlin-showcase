package eva.sys

enum class SortKey(val label: String) {
    PID("PID"),
    NAME("NAME"),
    USER("USER"),
    CPU("CPU%"),
    MEM("MEM"),
    THREADS("THR"),
    STATE("ST"),
}

/** How the process table is ordered and narrowed. */
data class ProcQuery(
    val sort: SortKey = SortKey.CPU,
    val descending: Boolean = true,
    val filter: String = "",
    val tree: Boolean = false,
) {
    /** Clicking a header: the same key reverses, a new key starts in its natural direction. */
    fun toggled(key: SortKey): ProcQuery =
        if (key == sort) copy(descending = !descending) else copy(sort = key, descending = naturalDescending(key))
}

/** Numbers sort biggest first, text A to Z. */
fun naturalDescending(key: SortKey): Boolean = when (key) {
    SortKey.CPU, SortKey.MEM, SortKey.THREADS -> true
    SortKey.PID, SortKey.NAME, SortKey.USER, SortKey.STATE -> false
}

/** A table row: the process and its depth in tree mode (0 in list mode). */
data class ProcRow(val proc: ProcInfo, val depth: Int)

/** Matches name, user or command line (case-insensitive substring), or a PID prefix. Blank matches all. */
fun matches(p: ProcInfo, filter: String): Boolean {
    val f = filter.trim().lowercase()
    if (f.isEmpty()) return true
    if (p.pid.toString().startsWith(f)) return true
    return p.name.lowercase().contains(f) || p.user.lowercase().contains(f) || p.cmdline.lowercase().contains(f)
}

/** Total order for [key]; ties break on the PID, so the table never flickers between equal rows. */
fun compareProcs(a: ProcInfo, b: ProcInfo, key: SortKey, descending: Boolean): Int {
    val c = when (key) {
        SortKey.PID -> a.pid.compareTo(b.pid)
        SortKey.NAME -> a.name.lowercase().compareTo(b.name.lowercase())
        SortKey.USER -> a.user.compareTo(b.user)
        SortKey.CPU -> a.cpu.compareTo(b.cpu)
        SortKey.MEM -> a.rss.compareTo(b.rss)
        SortKey.THREADS -> a.threads.compareTo(b.threads)
        SortKey.STATE -> a.state.compareTo(b.state)
    }
    val directed = if (descending) -c else c
    return if (directed != 0) directed else a.pid.compareTo(b.pid)
}

/** The rows of the table for [q]: filtered, sorted, and in tree mode ordered parent-first with depths. */
fun queryProcs(procs: List<ProcInfo>, q: ProcQuery): List<ProcRow> {
    val kept = procs.filter { matches(it, q.filter) }
    val sorted = kept.sortedWith { a, b -> compareProcs(a, b, q.sort, q.descending) }
    if (!q.tree) return sorted.map { ProcRow(it, 0) }
    // Tree: a process whose parent is not in the kept set is a root. Siblings keep the sort order.
    val present = mutableSetOf<Int>()
    for (p in sorted) present.add(p.pid)
    val children = mutableMapOf<Int, MutableList<ProcInfo>>()
    val roots = mutableListOf<ProcInfo>()
    for (p in sorted) {
        if (p.ppid != p.pid && p.ppid in present) {
            children.getOrPut(p.ppid) { mutableListOf() }.add(p)
        } else {
            roots.add(p)
        }
    }
    val out = mutableListOf<ProcRow>()
    val visited = mutableSetOf<Int>()
    // Iterative DFS (no recursion depth limit; the visited set guards against a ppid cycle).
    val stack = mutableListOf<ProcRow>()
    for (i in roots.indices.reversed()) stack.add(ProcRow(roots[i], 0))
    while (stack.isNotEmpty()) {
        val row = stack.removeAt(stack.size - 1)
        if (row.proc.pid in visited) continue
        visited.add(row.proc.pid)
        out.add(row)
        val kids = children[row.proc.pid] ?: continue
        for (i in kids.indices.reversed()) stack.add(ProcRow(kids[i], row.depth + 1))
    }
    // Processes only reachable through a cycle (never roots): append them flat.
    for (p in sorted) if (p.pid !in visited) out.add(ProcRow(p, 0))
    return out
}

/** Clamps a scroll offset so the last page is full. */
fun clampScroll(first: Int, count: Int, visible: Int): Int {
    val max = if (count - visible > 0) count - visible else 0
    return if (first < 0) 0 else if (first > max) max else first
}
