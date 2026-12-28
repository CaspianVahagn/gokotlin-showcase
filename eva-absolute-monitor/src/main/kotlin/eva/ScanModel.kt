package eva

import eva.hud.Area
import eva.scan.BoardEntry
import eva.scan.BoardPlan
import eva.scan.ChipKind
import eva.scan.DemoScan
import eva.scan.DEMO_SCAN_SECONDS
import eva.scan.DiskScan
import eva.scan.ScanJob
import eva.scan.ScanNode
import eva.scan.ScanSort
import eva.scan.ScanState
import eva.scan.findings
import eva.scan.levelEntries
import eva.scan.planBoard
import eva.scan.reclaimable
import eva.scan.sortedChildren
import eva.sys.clampScroll
import go.os.userHomeDir
import go.os.getenv
import go.time.now as timeNow
import gokotlin.fs.exists

/** Seconds the scanning board shows at least, so that a short scan does not flash. */
const val SCAN_MIN_SECONDS: Double = 1.0

/** Seconds the finished board takes to be painted after a scan. */
const val REPLAY_SECONDS: Double = 2.5

/** Where `/nix/store` would be (shown as an info row when it exists, scanned only on request). */
const val NIX_STORE = "/nix/store"

/**
 * The state of the Absolute Scan view: the scan jobs, the level being looked at, the side list,
 * the board plans of the last frame and the pointer. UI thread only; the disk walk runs on its own
 * goroutines and is read through [ScanJob].
 */
class ScanModel(val demo: Boolean) {
    /** The job shown. */
    var job: ScanJob? = null
        private set

    /** The home scan, kept while another root (the Nix store) is shown. */
    private var homeJob: ScanJob? = null

    /** The directory whose board is shown (null until the scan is done). */
    var level: ScanNode? = null
        private set

    var sort: ScanSort = ScanSort.SIZE
        private set

    /** The side list shows all findings of the scan instead of the level. */
    var findingsTab: Boolean = false
        private set

    var scroll: Int = 0
        private set
    var visibleRows: Int = 20
        private set

    /** Keyboard selection in the side list, or -1. */
    var selected: Int = -1
        private set

    /** The entry the inspector shows: the last one hovered or selected (it stays when the pointer leaves). */
    var inspected: BoardEntry? = null
        private set

    /** The node to highlight on the board after a jump from the findings list. */
    var focus: ScanNode? = null
        private set

    /**
     * Demo screenshots: the frozen progress 0..1 over both phases of a scan, or -1. Below 0.5 the walk is at
     * twice that; from 0.5 the replay of the board is at (p - 0.5) * 2; 1 is the finished board.
     */
    var frozenAt: Double = -1.0

    /** Seconds into the replay that paints the finished board after a scan, or -1 when none runs. */
    var replay: Double = -1.0
        private set

    /** [clock] when the scanning board of the job came up, or -1. */
    private var scanFrom = -1.0

    /** Seconds the scan line has been running. */
    val scanSeconds: Double
        get() = if (demo && frozenAt >= 0.0) frozenAt * 2.0 * DEMO_SCAN_SECONDS else if (scanFrom < 0.0) 0.0 else clock - scanFrom

    /** Called when a walk is over or a tree was dropped: a good moment to give memory back. */
    var onGarbage: () -> Unit = {}

    val nixStoreExists: Boolean = !demo && exists(NIX_STORE)

    /** Bumped for every new job (part of the board cache key). */
    var generation: Int = 0
        private set

    private var clock = 0.0

    private var cachedFindings: List<ScanNode>? = null
    private var cachedFindingsRoot: ScanNode? = null
    private var cachedRows: List<ScanNode> = emptyList()
    private var cachedRowsLevel: ScanNode? = null
    private var cachedRowsSort = ScanSort.SIZE
    private var cachedReclaim = -1L

    /** The board of the last frame and the box it was drawn in. */
    var plan: BoardPlan? = null
        private set
    private var planLevel: ScanNode? = null
    private var planArea = Area.ZERO

    /** The side-list rows of the last frame: their boxes and nodes (for the pointer). */
    private val rowAreas = mutableListOf<Area>()
    private val rowNodes = mutableListOf<ScanNode>()

    /** The chip under the pointer (or under the hovered list row), an index into [plan]'s chips, or -1. */
    var hotChip: Int = -1
        private set

    /** The list row node under the pointer. */
    var hotRow: ScanNode? = null
        private set

    val running: Boolean get() = job?.progress()?.state == ScanState.RUNNING

    /** The finished tree, if any. */
    val root: ScanNode? get() = job?.result()

    // ---- jobs ------------------------------------------------------------------------------------

    /** Starts the home scan unless one is running or finished. */
    fun ensureStarted() {
        val j = job
        if (j != null) {
            val st = j.progress().state
            if (st == ScanState.RUNNING || st == ScanState.DONE) return
        }
        startHome()
    }

    fun startHome() {
        job?.cancel()
        val j: ScanJob = if (demo) DemoScan(if (frozenAt < 0.0) -1.0 else minOf(1.0, 2.0 * frozenAt)) else {
            val d = DiskScan(homeDirectory(), true, timeNow().unix())
            d.start()
            d
        }
        homeJob = j
        use(j)
    }

    /** Scans the Nix store (outside home, so only on request). */
    fun startNixStore() {
        val d = DiskScan(NIX_STORE, false, timeNow().unix())
        d.start()
        use(d)
    }

    /** Back to the home scan from another root. */
    fun showHome() {
        val h = homeJob
        if (h == null || h === job) return
        job?.cancel()
        use(h)
        // Seen before: no replay.
        level = h.result()
    }

    val showingHome: Boolean get() = job != null && job === homeJob

    private fun use(j: ScanJob) {
        job = j
        generation++
        selected = -1
        scroll = 0
        replay = -1.0
        scanFrom = -1.0
        val dropped = cachedFindingsRoot != null || cachedRowsLevel != null || plan != null
        forgetNodes()
        if (dropped) onGarbage()
    }

    /** Drops everything that points into a tree, so that a rescan or a cancelled scan frees the old one. */
    private fun forgetNodes() {
        level = null
        focus = null
        inspected = null
        plan = null
        planLevel = null
        hotChip = -1
        hotRow = null
        rowAreas.clear()
        rowNodes.clear()
        cachedFindings = null
        cachedFindingsRoot = null
        cachedRows = emptyList()
        cachedRowsLevel = null
        cachedReclaim = -1L
    }

    /** Leaving the view: a running scan is cancelled (it starts again on return); a finished one is kept. */
    fun leave() {
        val j = job ?: return
        if (j.progress().state == ScanState.RUNNING) {
            j.cancel()
            job = null
            if (homeJob === j) homeJob = null
            forgetNodes()
            onGarbage()
            return
        }
        // Coming back shows the finished board at once.
        endReplay()
        if (level == null) level = j.result()
    }

    /** Throws the result away and scans again. */
    fun rescan() {
        if (showingHome || job == null) startHome() else startNixStore()
    }

    /**
     * Advances the demo, picks up a finished tree and runs the replay; true while frames are needed (the
     * scanning board and the replay). Without [animate] the finished board shows at once.
     */
    fun tick(dt: Double, animate: Boolean): Boolean {
        clock += dt
        val j = job ?: return false
        j.advance(dt)
        // Read before the result: a walk that finishes in between then gets one more frame, which picks its tree up.
        val state = j.progress().state
        val frozen = demo && frozenAt >= 0.0
        if (replay >= 0.0) {
            if (!frozen) replay += dt
            if (replay >= REPLAY_SECONDS) endReplay()
        } else if (level == null) {
            if (scanFrom < 0.0) scanFrom = clock
            val r = j.result()
            if (r != null) {
                if (frozen && frozenAt >= 0.5 && frozenAt < 1.0) {
                    level = r
                    replay = (frozenAt - 0.5) * 2.0 * REPLAY_SECONDS
                } else if (!animate || frozen) {
                    level = r
                } else if (clock - scanFrom >= SCAN_MIN_SECONDS) {
                    level = r
                    replay = 0.0
                }
                return true
            }
        }
        return state == ScanState.RUNNING || replay >= 0.0
    }

    /** Shows the finished board at once; false when no replay runs. */
    fun endReplay(): Boolean {
        if (replay < 0.0) return false
        replay = -1.0
        onGarbage()
        return true
    }

    // ---- navigation ------------------------------------------------------------------------------

    fun enter(node: ScanNode) {
        endReplay()
        if (node.children.isEmpty() && node.files == 0) return
        level = node
        scroll = 0
        selected = -1
        focus = null
        hotChip = -1
    }

    /** Shows the level of [node] (a breadcrumb segment). */
    fun goTo(node: ScanNode) {
        endReplay()
        if (node === level) return
        val old = level
        level = node
        scroll = 0
        selected = -1
        focus = old?.trail()?.firstOrNull { it.parent === node }
        hotChip = -1
    }

    /** One level up; false at the root. */
    fun up(): Boolean {
        val l = level ?: return false
        val p = l.parent ?: return false
        level = p
        scroll = 0
        selected = rows().indexOfFirst { it === l }
        focus = l
        hotChip = -1
        return true
    }

    /** Shows the level of [node]'s parent with [node] highlighted (a finding). */
    fun reveal(node: ScanNode) {
        endReplay()
        val p = node.parent ?: node
        level = p
        findingsTab = false
        focus = node
        inspected = entryOf(node)
        selected = rows().indexOfFirst { it === node }
        scroll = maxOf(0, selected - visibleRows / 2)
    }

    fun setSort(s: ScanSort) {
        endReplay()
        sort = s
        selected = -1
        scroll = 0
    }

    fun cycleSort() = setSort(ScanSort.values()[(sort.ordinal + 1) % ScanSort.values().size])

    fun showFindings(on: Boolean) {
        endReplay()
        findingsTab = on
        selected = -1
        scroll = 0
    }

    fun scrollBy(n: Int) {
        scroll = clampScroll(scroll + n, rows().size, visibleRows)
    }

    fun onRows(n: Int) {
        visibleRows = n
    }

    fun moveSelection(delta: Int) {
        val rs = rows()
        if (rs.isEmpty()) return
        selected = if (selected < 0) 0 else maxOf(0, minOf(rs.size - 1, selected + delta))
        if (selected < scroll) scroll = selected
        if (selected >= scroll + visibleRows) scroll = selected - visibleRows + 1
        focus = rs[selected]
        inspected = entryOf(rs[selected])
    }

    /** Opens the selected row: a finding is revealed, a directory entered. */
    fun openSelected(): Boolean {
        val rs = rows()
        if (selected < 0 || selected >= rs.size) return false
        open(rs[selected])
        return true
    }

    /** A click on a list row. */
    fun open(node: ScanNode) {
        if (findingsTab) reveal(node) else enter(node)
    }

    // ---- data for the views ----------------------------------------------------------------------

    /** The rows of the side list: the level's children in [sort] order, or the findings. */
    fun rows(): List<ScanNode> {
        val r = root ?: return emptyList()
        if (findingsTab) {
            if (cachedFindingsRoot !== r || cachedFindings == null) {
                cachedFindings = findings(r)
                cachedFindingsRoot = r
            }
            return cachedFindings!!
        }
        val l = level ?: return emptyList()
        if (cachedRowsLevel !== l || cachedRowsSort != sort) {
            cachedRows = sortedChildren(l, sort)
            cachedRowsLevel = l
            cachedRowsSort = sort
        }
        return cachedRows
    }

    /** Bytes of all reclaimable candidates of the scan. */
    fun reclaimableTotal(): Long {
        val r = root ?: return 0L
        if (cachedReclaim < 0L) cachedReclaim = reclaimable(r)
        return cachedReclaim
    }

    fun staleCount(): Int {
        val r = root ?: return 0
        if (cachedFindingsRoot !== r || cachedFindings == null) {
            cachedFindings = findings(r)
            cachedFindingsRoot = r
        }
        return cachedFindings!!.count { it.stale }
    }

    /** The plan of the finished level for a board drawn in [a] (recomputed when the level or the box changes). */
    fun boardPlan(a: Area): BoardPlan {
        val l = level!!
        val p = plan
        if (p != null && planLevel === l && planArea == a) return p
        val np = planBoard(levelEntries(l), l.bytes, a)
        plan = np
        planLevel = l
        planArea = a
        hotChip = -1
        return np
    }

    /** The board without packages, for the scan: the CPU and the bus where the finished board has them. */
    fun emptyPlan(a: Area): BoardPlan = planBoard(emptyList(), 0L, a, false)

    /** Called while building the view: the list rows of this frame are recorded as they are drawn. */
    fun beginFrame() {
        rowAreas.clear()
        rowNodes.clear()
    }

    fun recordRow(a: Area, node: ScanNode) {
        rowAreas.add(a)
        rowNodes.add(node)
    }

    /**
     * The pointer moved: finds the chip or list row under it with the geometry of the last frame, so
     * the next frame highlights the chip on the board and its row in the list together, and the
     * inspector follows. Leaving everything keeps the inspector on the last entry. True when the hot
     * row, the hot chip or what the inspector shows changed (the frame must be redrawn).
     */
    fun pointer(x: Float, y: Float, inside: Boolean): Boolean {
        val oldRow = hotRow
        val oldChip = hotChip
        val oldInspected = inspected
        hotRow = null
        hotChip = -1
        // Nothing to point at while the board is being painted.
        if (inside && replay < 0.0) findHot(x, y)
        return hotRow !== oldRow || hotChip != oldChip || inspected !== oldInspected
    }

    private fun findHot(x: Float, y: Float) {
        val p = plan
        for (i in rowAreas.indices) {
            if (rowAreas[i].contains(x, y)) {
                val n = rowNodes[i]
                hotRow = n
                inspect(entryOf(n))
                if (p != null) hotChip = p.chips.indexOfFirst { it.entry.node === n }
                return
            }
        }
        if (p != null && level != null) {
            val i = p.chipAt(x, y)
            if (i >= 0) {
                hotChip = i
                inspect(p.chips[i].entry)
                hotRow = p.chips[i].entry.node
            }
        }
    }

    /** Shows [e] in the inspector; an entry of the node already shown is kept (the inspector draws a node's entry from the node). */
    private fun inspect(e: BoardEntry) {
        val cur = inspected
        if (cur === e) return
        val n = e.node
        if (cur != null && n != null && cur.node === n) return
        inspected = e
    }

    /** The chip to highlight on the board: the hot one, else the focused node's. */
    fun highlightChip(p: BoardPlan): Int {
        if (hotChip >= 0 && hotChip < p.chips.size) return hotChip
        val f = focus ?: return -1
        return p.chips.indexOfFirst { it.entry.node === f }
    }

    /** The absolute path of [node] in the shown scan. */
    fun pathOf(node: ScanNode): String = node.absPath(job?.rootPath ?: "")

    /** `~/a/b` for the home scan, the absolute path otherwise. */
    fun displayPath(node: ScanNode): String {
        val j = job ?: return node.name
        val rel = node.relPath()
        if (j.isHome) return if (rel.isEmpty()) "~" else "~/" + rel
        return if (rel.isEmpty()) j.rootPath else j.rootPath + "/" + rel
    }
}

/** The board entry of a node (for the inspector). */
fun entryOf(n: ScanNode): BoardEntry = BoardEntry(n.name, n.bytes, ChipKind.DIR, n, n.rule, n.stale, n.staleDays, 0)

/** The home directory: os.UserHomeDir, else $HOME, else `/`. */
fun homeDirectory(): String {
    val h = try {
        userHomeDir()
    } catch (e: Exception) {
        getenv("HOME")
    }
    return if (h.isEmpty()) "/" else h
}
