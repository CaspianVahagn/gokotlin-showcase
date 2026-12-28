package eva.scan

/*
 * The scanned tree. While a scan runs, a worker writes nodes under the scanner's lock; once the
 * scan is DONE nothing writes any more and the UI reads the tree without a lock.
 */

/**
 * One directory. Sizes are apparent sizes (st_size), as `du --apparent-size`.
 *
 * A home directory has hundreds of thousands of these, so a node holds only what every directory
 * needs (64 bytes); the rest is in [ScanExtra], which leaves without findings do not have.
 */
// The node is kept small by having few fields rather than narrow ones.
class ScanNode(val name: String, val parent: ScanNode?) {
    /** Bytes of the subtree: the directory entry itself, its files, its subdirectories (grows while scanning). */
    var bytes: Long = 0L

    /** Entries in the subtree (files and directories), itself not counted. */
    var items: Long = 0L

    /** Newest file modification time (Unix seconds) in the subtree; offender subtrees below it are left out. 0: none. */
    var newest: Long = 0L

    /** An ancestor is an offender: this one is part of it and is not counted again. */
    var inOffender: Boolean = false

    /** A project marker file sits in it. */
    var marker: Boolean = false

    /** A project untouched for [staleDays] days that holds a large offender. */
    var stale: Boolean = false

    /** The subtree is complete. */
    var done: Boolean = false

    private var extra: ScanExtra? = null

    /** The subdirectories. */
    val children: List<ScanNode> get() {
        val e = extra
        return if (e == null) emptyList() else e.children
    }

    /** Sets the subdirectories. The list is kept as it is (not copied). */
    fun adopt(kids: List<ScanNode>) {
        if (kids.isNotEmpty() || extra != null) ensureExtra().children = kids
    }

    /** Non-directory entries directly in it: the entries of the subtree that are not in a subdirectory. */
    val files: Int get() {
        var below = 0L
        for (c in children) below += c.items + 1L
        return (items - below).toInt()
    }

    /** Entries of the subtree that could not be read (permission, vanished). */
    var unreadable: Long
        get() {
            val e = extra
            return if (e == null) 0L else e.unreadable
        }
        set(v) {
            if (v != 0L || extra != null) ensureExtra().unreadable = v
        }

    /** Directories of the subtree on another filesystem (not entered, as `du -x`). */
    var otherFs: Long
        get() {
            val e = extra
            return if (e == null) 0L else e.otherFs
        }
        set(v) {
            if (v != 0L || extra != null) ensureExtra().otherFs = v
        }

    /** Its own classification. */
    var rule: OffenderRule?
        get() {
            val e = extra
            return if (e == null) null else e.rule
        }
        set(v) {
            if (v != null || extra != null) ensureExtra().rule = v
        }

    /** Days a stale project has been untouched, else 0. */
    var staleDays: Int
        get() {
            val e = extra
            return if (e == null) 0 else e.staleDays
        }
        set(v) {
            if (v != 0 || extra != null) ensureExtra().staleDays = v
        }

    /** Subdirectories not done yet (scanner bookkeeping). */
    var pending: Int
        get() {
            val e = extra
            return if (e == null) 0 else e.pending
        }
        set(v) {
            if (v != 0 || extra != null) ensureExtra().pending = v
        }

    private fun ensureExtra(): ScanExtra {
        var e = extra
        if (e == null) {
            e = ScanExtra()
            extra = e
        }
        return e
    }

    val isOffender: Boolean get() = rule != null

    /** An offender that is not inside another: what the reclaimable total counts. */
    val isTopOffender: Boolean get() = rule != null && !inOffender

    val depth: Int get() {
        var d = 0
        var p = parent
        while (p != null) {
            d++
            p = p.parent
        }
        return d
    }

    /** The nodes from the root down to this one. */
    fun trail(): List<ScanNode> {
        val up = mutableListOf<ScanNode>()
        var n: ScanNode? = this
        while (n != null) {
            up.add(n)
            n = n.parent
        }
        val out = mutableListOf<ScanNode>()
        for (i in up.indices) out.add(up[up.size - 1 - i])
        return out
    }

    /** The path below the root (`a/b`); "" for the root. */
    fun relPath(): String {
        val t = trail()
        val sb = StringBuilder()
        for (i in 1 until t.size) {
            if (i > 1) sb.append('/')
            sb.append(t[i].name)
        }
        return sb.toString()
    }

    /** The absolute path, given the absolute path of the root. */
    fun absPath(rootPath: String): String {
        val r = relPath()
        return if (r.isEmpty()) rootPath else rootPath + "/" + r
    }

    /** Bytes of the entries that are not subdirectories (the "files" passive of a board). */
    val looseBytes: Long get() {
        var sub = 0L
        for (c in children) sub += c.bytes
        val v = bytes - sub
        return if (v < 0L) 0L else v
    }

    fun child(name: String): ScanNode? = children.firstOrNull { it.name == name }
}

/** What only some directories have (subdirectories, a finding, unreadable entries); see [ScanNode]. */
private class ScanExtra {
    var children: List<ScanNode> = emptyList()
    var rule: OffenderRule? = null
    var unreadable: Long = 0L
    var otherFs: Long = 0L
    var staleDays: Int = 0
    var pending: Int = 0
}

/**
 * Adds [bytes] and [items] to [node] and every ancestor, and [newestFile] as far up as no offender
 * boundary is crossed (a project's age ignores its node_modules). The scanner calls this under its
 * lock as directories are listed, so partial sizes grow while the scan runs.
 */
fun addUp(node: ScanNode, bytes: Long, items: Long, newestFile: Long) {
    var n: ScanNode? = node
    var mtime = newestFile
    while (n != null) {
        n.bytes += bytes
        n.items += items
        if (mtime > n.newest) n.newest = mtime
        // Leaving an offender: its files do not age the directories above it.
        if (n.rule != null) mtime = 0L
        n = n.parent
    }
}

/** Below this size an offender does not make a project stale-worthy. */
const val STALE_MIN_OFFENDER: Long = 50L * 1024L * 1024L

/** Days without a modified file before a project counts as stale. */
const val STALE_DAYS: Int = 14

/**
 * Marks stale projects after a scan: a directory with a project marker, outside every offender,
 * whose newest file (offender subtrees left out) is older than [STALE_DAYS] at [now] (Unix seconds),
 * and that holds a project-local offender of at least [STALE_MIN_OFFENDER] bytes. Only the outermost
 * such project is marked (an inner one is part of its stale parent). Iterative: deep trees are fine.
 */
fun markStale(root: ScanNode, now: Long) {
    val stack = mutableListOf(root)
    while (stack.isNotEmpty()) {
        val n = stack.removeAt(stack.size - 1)
        n.stale = false
        n.staleDays = 0
        if (n.rule != null || n.inOffender) continue
        if (n.marker && n.newest > 0L) {
            val age = now - n.newest
            if (age > STALE_DAYS.toLong() * 86400L && largestProjectOffender(n) != null) {
                n.stale = true
                n.staleDays = (age / 86400L).toInt()
                continue
            }
        }
        for (c in n.children) stack.add(c)
    }
}

/** The largest top-level offender inside [project] that a project produces (node_modules, target, ...), at least [STALE_MIN_OFFENDER]. */
fun largestProjectOffender(project: ScanNode): ScanNode? {
    var best: ScanNode? = null
    val stack = mutableListOf<ScanNode>()
    for (c in project.children) stack.add(c)
    while (stack.isNotEmpty()) {
        val n = stack.removeAt(stack.size - 1)
        val r = n.rule
        if (r != null) {
            val b = best
            if (r.kind != MatchKind.HOME && n.bytes >= STALE_MIN_OFFENDER && (b == null || n.bytes > b.bytes)) best = n
            continue
        }
        for (c in n.children) stack.add(c)
    }
    return best
}

/** Bytes of the top offenders in the subtree of [node] (itself included): the reclaimable candidates. */
fun reclaimable(node: ScanNode): Long {
    if (node.rule != null) return node.bytes
    var sum = 0L
    val stack = mutableListOf<ScanNode>()
    for (c in node.children) stack.add(c)
    while (stack.isNotEmpty()) {
        val n = stack.removeAt(stack.size - 1)
        if (n.rule != null) {
            sum += n.bytes
            continue
        }
        for (c in n.children) stack.add(c)
    }
    return sum
}

/**
 * Every finding of the tree, largest first: top offenders, offenders matched by a home path inside
 * another offender (`.cache/go-build` in `.cache`), and stale projects.
 */
fun findings(root: ScanNode): List<ScanNode> {
    val out = mutableListOf<ScanNode>()
    val stack = mutableListOf(root)
    while (stack.isNotEmpty()) {
        val n = stack.removeAt(stack.size - 1)
        val r = n.rule
        if (n.stale || (r != null && (!n.inOffender || r.kind == MatchKind.HOME))) out.add(n)
        for (c in n.children) stack.add(c)
    }
    out.sortWith(compareByDescending<ScanNode> { it.bytes }.thenBy { it.name })
    return out
}

/** Sort orders of the side list. */
enum class ScanSort(val label: String) {
    SIZE("SIZE"),
    NAME("NAME"),
    OFFENDERS("OFFENDERS FIRST"),
}

/** The children of [node] in [sort] order (ties by name, so the order is stable). */
fun sortedChildren(node: ScanNode, sort: ScanSort): List<ScanNode> {
    val xs = node.children.toMutableList()
    when (sort) {
        ScanSort.SIZE -> xs.sortWith(compareByDescending<ScanNode> { it.bytes }.thenBy { it.name })
        ScanSort.NAME -> xs.sortWith(compareBy<ScanNode> { it.name.lowercase() }.thenBy { it.name })
        ScanSort.OFFENDERS -> xs.sortWith(compareByDescending<ScanNode> { flagRank(it) }.thenByDescending { it.bytes }.thenBy { it.name })
    }
    return xs
}

/** 2: offender or stale, 1: holds one, 0: clean. */
fun flagRank(n: ScanNode): Int = if (n.rule != null || n.stale) 2 else if (reclaimableQuick(n)) 1 else 0

private fun reclaimableQuick(n: ScanNode): Boolean {
    for (c in n.children) if (c.rule != null || c.stale) return true
    return false
}
