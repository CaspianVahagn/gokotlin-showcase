package eva.scan

import gokotlin.concurrent.withLock
import go.sync.Mutex
import go.sync.atomic.Bool as AtomicBool
import go.os.readDir
import go.syscall.lstat
import go.syscall.Stat_t
import go.time.now as timeNow

enum class ScanState { RUNNING, DONE, FAILED, CANCELLED }

/** A consistent copy of a scan's counters (taken under the scanner's lock). */
class ScanProgress(
    val dirs: Long,
    val files: Long,
    val bytes: Long,
    val unreadable: Long,
    val current: String,
    val seconds: Double,
    val state: ScanState,
    val message: String,
)

/** A top-level entry as known so far, for the loading board. */
class LiveEntry(val name: String, val bytes: Long, val done: Boolean, val rule: OffenderRule?, val node: ScanNode?)

/** A running or finished scan: the real disk walk or the demo. */
interface ScanJob {
    /** The absolute path of the scanned root. */
    val rootPath: String

    /** True when the root is the home directory (home rules apply, `~` in the breadcrumb). */
    val isHome: Boolean

    fun progress(): ScanProgress

    /** The complete tree once the scan is DONE, else null. */
    fun result(): ScanNode?

    /** The root's subdirectories with their sizes so far. */
    fun live(): List<LiveEntry>

    /** Advances simulated time (the demo); the disk scan ignores it. */
    fun advance(dt: Double)

    /** Stops the walk; the job then reports CANCELLED and its tree is dropped. */
    fun cancel()
}

/** Places in one shared block of child lists. */
private const val CHILD_BLOCK = 8192

/** Goroutines that list directories at the same time (besides the one that starts the walk). */
const val SCAN_WORKERS = 8

/**
 * Walks [rootPath] on goroutines: `os.ReadDir` per directory and `syscall.Lstat` per entry, never
 * following symlinks and never leaving the root's filesystem (device id, as `du -x`). Hard-linked
 * files count once. Unreadable entries are skipped and counted. Read-only: nothing on disk changes.
 *
 * Parallelism is bounded by a channel of [SCAN_WORKERS] slots: a directory gets a goroutine of its
 * own when a slot is free and is walked inline otherwise, so the walk never blocks on itself.
 */
class DiskScan(override val rootPath: String, override val isHome: Boolean, private val now: Long) : ScanJob {
    private val mu = Mutex()
    private val stopped = AtomicBool()
    private val slots = Chan<Boolean>(SCAN_WORKERS)
    private val root = ScanNode(if (isHome) "~" else rootPath, null)
    /** Hard-linked files counted so far; dropped when the scan is done. */
    private var seenInodes = HashSet<Long>()

    /**
     * The child lists are views into shared blocks: one heap object for thousands of directories instead of one
     * each, which halves the lists' share of every collection while the tree is kept. Under the lock.
     */
    private var block = ArrayList<ScanNode>()
    private var blockSize = CHILD_BLOCK
    private var rootDev = 0L
    private var dirs = 0L
    private var files = 0L
    private var unreadable = 0L
    private var current = ""
    private var state = ScanState.RUNNING
    private var message = ""
    private val started = timeNow()
    private var seconds = 0.0

    /** Starts the walk on its own goroutine. */
    fun start() {
        val st = Stat_t()
        try {
            lstat(rootPath, st)
        } catch (e: Exception) {
            mu.withLock {
                state = ScanState.FAILED
                message = "CANNOT READ " + rootPath + " // " + (e.message ?: "")
            }
            return
        }
        rootDev = st.dev.toLong()
        addUp(root, st.size, 0L, 0L)
        go {
            try {
                walk(root, rootPath, Stat_t())
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    private fun fail(e: Exception) {
        mu.withLock {
            if (state == ScanState.RUNNING) {
                state = ScanState.FAILED
                message = "SCAN FAILED // " + (e.message ?: "unknown error")
            }
        }
    }

    override fun cancel() {
        stopped.store(true)
        mu.withLock {
            if (state == ScanState.RUNNING) state = ScanState.CANCELLED
        }
    }

    override fun advance(dt: Double) {}

    override fun progress(): ScanProgress = mu.withLock {
        val secs = if (state == ScanState.RUNNING) timeNow().sub(started).seconds() else seconds
        ScanProgress(dirs, files, root.bytes, unreadable, current, secs, state, message)
    }

    override fun result(): ScanNode? = mu.withLock { if (state == ScanState.DONE) root else null }

    override fun live(): List<LiveEntry> = mu.withLock {
        root.children.map { LiveEntry(it.name, it.bytes, it.done, it.rule, it) }
    }

    /** Lists [node] at [path], then walks its subdirectories (inline or on a free slot). [st] is this goroutine's buffer. */
    private fun walk(node: ScanNode, path: String, st: Stat_t) {
        if (stopped.load()) return
        val kids = list(node, path, st)
        for (kid in kids) {
            val kidPath = path + "/" + kid.name
            var spawned = false
            select {
                onSend(slots, true) { spawned = true }
                default {}
            }
            if (spawned) {
                go {
                    try {
                        walk(kid, kidPath, Stat_t())
                    } catch (e: Exception) {
                        fail(e)
                    } finally {
                        slots.receive()
                    }
                }
            } else {
                walk(kid, kidPath, st)
            }
        }
    }

    /** Reads one directory and records it; returns the subdirectories to walk. Never throws for an unreadable entry. */
    private fun list(node: ScanNode, path: String, st: Stat_t): List<ScanNode> {
        val entries = try {
            readDir(path)
        } catch (e: Exception) {
            null
        }
        if (entries == null) {
            mu.withLock {
                dirs++
                addUnreadable(node, 1L)
                finish(node)
            }
            return emptyList()
        }
        val markers = ArrayList<String>()
        for (e in entries) if (!e.isDir() && isProjectMarker(e.name())) markers.add(e.name())
        var looseBytes = 0L
        var looseCount = 0
        var newestFile = 0L
        var bad = 0L
        var otherFs = 0L
        val linkInodes = ArrayList<Long>()
        val linkSizes = ArrayList<Long>()
        val subNames = ArrayList<String>()
        val subSizes = ArrayList<Long>()
        for (e in entries) {
            val name = e.name()
            try {
                lstat(path + "/" + name, st)
            } catch (ex: Exception) {
                bad++
                continue
            }
            if (e.isDir()) {
                if (st.dev.toLong() != rootDev) {
                    otherFs++
                    continue
                }
                subNames.add(name)
                subSizes.add(st.size)
            } else {
                looseCount++
                if (st.nlink > 1UL) {
                    linkInodes.add(st.ino.toLong())
                    linkSizes.add(st.size)
                } else {
                    looseBytes += st.size
                }
                val mtime = st.mtim.sec
                if (mtime > newestFile) newestFile = mtime
            }
        }
        val kids = ArrayList<ScanNode>(subNames.size)
        var shared = emptyList<ScanNode>()
        val inOffender = node.rule != null || node.inOffender
        val rel = if (path.length > rootPath.length) path.substring(rootPath.length + 1) else ""
        mu.withLock {
            for (i in linkInodes.indices) if (seenInodes.add(linkInodes[i])) looseBytes += linkSizes[i]
            node.marker = markers.isNotEmpty()
            node.otherFs += otherFs
            var subBytes = 0L
            for (i in subNames.indices) {
                val kid = ScanNode(subNames[i], node)
                kid.rule = classify(if (rel.isEmpty()) subNames[i] else rel + "/" + subNames[i], subNames[i], markers, inOffender, isHome)
                kid.inOffender = inOffender
                kid.bytes = subSizes[i]
                subBytes += subSizes[i]
                kids.add(kid)
            }
            shared = share(kids)
            node.adopt(shared)
            node.pending = kids.size
            dirs++
            files += looseCount.toLong()
            current = path
            addUp(node, looseBytes + subBytes, looseCount.toLong() + kids.size.toLong(), newestFile)
            if (bad > 0L) addUnreadable(node, bad)
            if (otherFs > 0L) {
                var p = node.parent
                while (p != null) {
                    p.otherFs += otherFs
                    p = p.parent
                }
            }
            if (kids.isEmpty()) finish(node)
        }
        return shared
    }

    /** [kids] copied into the current block. A block is never appended to past its size, so the views stay. */
    private fun share(kids: List<ScanNode>): List<ScanNode> {
        if (kids.isEmpty()) return kids
        if (blockSize + kids.size > CHILD_BLOCK) {
            if (kids.size >= CHILD_BLOCK / 4) return kids
            block = ArrayList<ScanNode>(CHILD_BLOCK)
            blockSize = 0
        }
        val from = blockSize
        block.addAll(kids)
        blockSize += kids.size
        return block.subList(from, blockSize)
    }

    private fun addUnreadable(node: ScanNode, n: Long) {
        unreadable += n
        var p: ScanNode? = node
        while (p != null) {
            p.unreadable += n
            p = p.parent
        }
    }

    /** Marks [node] complete and its ancestors whose last pending subdirectory it was. Under the lock. */
    private fun finish(node: ScanNode) {
        var n = node
        while (true) {
            n.done = true
            val p = n.parent
            if (p == null) {
                complete()
                return
            }
            p.pending--
            if (p.pending > 0) return
            n = p
        }
    }

    /** The whole tree is listed: mark stale projects, then publish. Under the lock; no worker touches the tree any more. */
    private fun complete() {
        if (state != ScanState.RUNNING) return
        markStale(root, now)
        seenInodes = HashSet<Long>()
        block = ArrayList<ScanNode>()
        seconds = timeNow().sub(started).seconds()
        current = ""
        state = ScanState.DONE
    }
}
