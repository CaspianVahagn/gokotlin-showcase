package eva.scan

import eva.sys.Lcg

/** "Now" of the demo tree (2026-12-21 00:00 UTC), so stale ages are the same on every run. */
const val DEMO_NOW: Long = 1797811200L

/** How long the simulated scan takes, in seconds. */
const val DEMO_SCAN_SECONDS: Double = 4.0

private const val KiB = 1024L
private const val MiB = 1024L * 1024L
private const val GiB = 1024L * 1024L * 1024L

/** Builds a demo tree as the scanner would record it (sizes, items, ages, classification). */
private class DemoBuilder(val root: ScanNode, val rnd: Lcg) {
    /** The marker file of each demo project. */
    val markersOf = mutableMapOf<ScanNode, List<String>>()

    /** A subdirectory of [parent] with [loose] bytes in [files] files, last modified [ageDays] ago. */
    fun dir(parent: ScanNode, name: String, loose: Long = 0L, files: Int = 0, ageDays: Int = 30, marker: String = ""): ScanNode {
        val kid = ScanNode(name, parent)
        val inOffender = parent.rule != null || parent.inOffender
        val rel = if (parent.parent == null) name else parent.relPath() + "/" + name
        kid.rule = classify(rel, name, markersOf[parent] ?: emptyList(), inOffender, true)
        kid.inOffender = inOffender
        kid.marker = marker.isNotEmpty()
        if (marker.isNotEmpty()) markersOf[kid] = listOf(marker)
        kid.done = true
        parent.adopt(parent.children + kid)
        addUp(parent, 0L, 1L, 0L)
        addUp(kid, 4L * KiB + loose, files.toLong(), if (files > 0) DEMO_NOW - ageDays.toLong() * 86400L - (rnd.next() * 3600.0).toLong() else 0L)
        return kid
    }

    /** [count] generic subdirectories named [prefix]NN sharing [total] bytes unevenly. */
    fun filler(parent: ScanNode, prefix: String, count: Int, total: Long, ageDays: Int) {
        val weights = DoubleArray(count)
        var sum = 0.0
        for (i in 0 until count) {
            val w = kotlin.math.exp(rnd.between(-2.2, 1.4))
            weights[i] = w
            sum += w
        }
        for (i in 0 until count) {
            val b = (total * (weights[i] / sum)).toLong()
            val name = prefix + (if (i < 10) "0" else "") + i.toString()
            val d = dir(parent, name, b * 3 / 4, 4 + (rnd.next() * 60.0).toInt(), ageDays + (rnd.next() * 40.0).toInt())
            dir(d, "data", b / 4, 2 + (rnd.next() * 20.0).toInt(), ageDays + (rnd.next() * 40.0).toInt())
        }
    }
}

/** The demo home directory: deterministic, with offenders of most categories and a few stale projects. */
fun demoTree(): ScanNode {
    val root = ScanNode("~", null)
    addUp(root, 4L * KiB, 0L, 0L)
    val b = DemoBuilder(root, Lcg(42L))
    root.done = true
    addUp(root, 40L * MiB, 31L, DEMO_NOW - 3600L)

    val cache = b.dir(root, ".cache", 120L * MiB, 40, 0)
    b.dir(cache, "go-build", 6L * GiB + 200L * MiB, 9000, 0)
    b.dir(cache, "JetBrains", 4L * GiB + 800L * MiB, 3000, 1)
    val hf = b.dir(cache, "huggingface", 0L, 0, 60)
    b.filler(hf, "model-", 6, 23L * GiB + 500L * MiB, 60)
    b.dir(cache, "mozilla", 1L * GiB + 100L * MiB, 1200, 0)
    b.dir(cache, "yay", 3L * GiB + 400L * MiB, 800, 90)
    b.dir(cache, "pip", 900L * MiB, 700, 40)
    b.dir(cache, "thumbnails", 240L * MiB, 5000, 2)
    b.dir(cache, "fontconfig", 2L * MiB, 12, 20)

    val local = b.dir(root, ".local")
    val share = b.dir(local, "share")
    val steam = b.dir(share, "Steam", 200L * MiB, 300, 4)
    b.filler(steam, "app-", 8, 38L * GiB, 4)
    b.dir(share, "JetBrains", 3L * GiB + 100L * MiB, 2400, 3)
    b.dir(share, "flatpak", 9L * GiB + 600L * MiB, 20000, 12)
    b.dir(share, "Trash", 2L * GiB + 300L * MiB, 140, 9)
    b.dir(share, "pnpm", 2L * GiB + 700L * MiB, 60000, 5)
    b.dir(share, "containers", 7L * GiB + 400L * MiB, 30000, 33)
    b.dir(share, "nvim", 400L * MiB, 4000, 6)
    b.dir(share, "godot", 1L * GiB + 200L * MiB, 60, 70)
    b.dir(local, "state", 30L * MiB, 40, 0)

    val gradle = b.dir(root, ".gradle")
    b.dir(gradle, "caches", 11L * GiB + 400L * MiB, 70000, 0)
    b.dir(gradle, "wrapper", 2L * GiB + 200L * MiB, 900, 20)
    b.dir(gradle, "daemon", 300L * MiB, 60, 0)
    val m2 = b.dir(root, ".m2")
    b.dir(m2, "repository", 3L * GiB + 900L * MiB, 15000, 50)
    b.dir(root, ".rustup", 5L * GiB + 300L * MiB, 30000, 21)
    val cargo = b.dir(root, ".cargo")
    b.dir(cargo, "registry", 2L * GiB + 400L * MiB, 40000, 21)
    b.dir(cargo, "git", 600L * MiB, 9000, 40)
    b.dir(cargo, "bin", 80L * MiB, 8, 21)
    b.dir(root, ".npm", 1L * GiB + 800L * MiB, 20000, 5)
    val go = b.dir(root, "go")
    val pkg = b.dir(go, "pkg")
    b.dir(pkg, "mod", 4L * GiB + 600L * MiB, 90000, 1)
    b.dir(go, "bin", 120L * MiB, 9, 10)
    b.dir(root, ".ollama", 18L * GiB + 200L * MiB, 30, 25)
    b.dir(root, ".android", 6L * GiB + 100L * MiB, 500, 140)
    val config = b.dir(root, ".config", 20L * MiB, 200, 0)
    b.dir(config, "Code", 1L * GiB + 400L * MiB, 6000, 0)
    val vscode = b.dir(root, ".vscode")
    b.dir(vscode, "extensions", 900L * MiB, 30000, 8)
    val v = b.dir(root, ".var")
    b.dir(v, "app", 2L * GiB + 800L * MiB, 9000, 3)
    b.dir(root, ".wine", 2L * GiB + 200L * MiB, 4000, 300)

    val dev = b.dir(root, "development", 0L, 0, 0)
    val eva = b.dir(dev, "eva-absolute-monitor", 200L * KiB, 12, 0, marker = "build.gradle.kts")
    b.dir(eva, "src", 1L * MiB, 60, 0)
    b.dir(eva, "build", 300L * MiB, 400, 0)
    b.dir(eva, ".gradle", 40L * MiB, 80, 0)
    val shop = b.dir(dev, "web-shop", 300L * KiB, 14, 63, marker = "package.json")
    b.dir(shop, "src", 30L * MiB, 400, 63)
    b.dir(shop, "node_modules", 1L * GiB + 400L * MiB, 90000, 63)
    b.dir(shop, ".next", 600L * MiB, 3000, 63)
    val dash = b.dir(dev, "old-dashboard", 100L * KiB, 9, 120, marker = "package.json")
    b.dir(dash, "src", 8L * MiB, 200, 120)
    b.dir(dash, "node_modules", 900L * MiB, 60000, 120)
    b.dir(dash, "dist", 40L * MiB, 30, 120)
    val ray = b.dir(dev, "rust-raytracer", 50L * KiB, 6, 21, marker = "Cargo.toml")
    b.dir(ray, "src", 2L * MiB, 40, 21)
    b.dir(ray, "target", 4L * GiB + 200L * MiB, 12000, 21)
    val api = b.dir(dev, "api-server", 80L * KiB, 10, 2, marker = "go.mod")
    b.dir(api, "internal", 4L * MiB, 120, 2)
    b.dir(api, "vendor", 120L * MiB, 4000, 2)
    val ml = b.dir(dev, "ml-notebooks", 60L * MiB, 40, 45, marker = "pyproject.toml")
    b.dir(ml, ".venv", 2L * GiB + 900L * MiB, 40000, 45)
    b.dir(ml, "data", 700L * MiB, 20, 45)
    val jam = b.dir(dev, "godot-jam", 40L * KiB, 5, 30, marker = "project.godot")
    b.dir(jam, ".godot", 800L * MiB, 3000, 30)
    b.dir(jam, "assets", 1L * GiB + 100L * MiB, 900, 30)
    b.filler(dev, "sandbox-", 14, 900L * MiB, 10)

    val docs = b.dir(root, "Documents", 300L * MiB, 400, 3)
    b.filler(docs, "folder-", 9, 2L * GiB + 900L * MiB, 3)
    val dl = b.dir(root, "Downloads", 3L * GiB, 120, 1)
    b.filler(dl, "archive-", 12, 11L * GiB + 700L * MiB, 8)
    val pics = b.dir(root, "Pictures", 200L * MiB, 60, 15)
    b.filler(pics, "album-", 10, 9L * GiB + 600L * MiB, 15)
    val vids = b.dir(root, "Videos", 1L * GiB, 8, 40)
    b.filler(vids, "clip-", 7, 21L * GiB + 400L * MiB, 40)
    val music = b.dir(root, "Music")
    b.filler(music, "artist-", 16, 4L * GiB + 100L * MiB, 200)
    markStale(root, DEMO_NOW)
    return root
}

/**
 * The demo scan: the [demoTree] revealed over [DEMO_SCAN_SECONDS] of simulated time, top-level
 * directory by directory (each takes time by its number of items). With [frozenAt] in 0..1 it stays
 * at that point (screenshots of the loading board).
 */
class DemoScan(frozenAt: Double = -1.0) : ScanJob {
    override val rootPath: String = "/home/demo"
    override val isHome: Boolean = true
    private val tree = demoTree()
    private val frozen = frozenAt >= 0.0
    private var t = if (frozen) frozenAt * DEMO_SCAN_SECONDS else 0.0
    private var cancelled = false

    /** Cumulative share of the scan time at which each top-level directory is done. */
    private val ends: DoubleArray
    private val totalDirs: Long
    private val paths: List<List<String>>

    init {
        val n = tree.children.size
        ends = DoubleArray(n)
        var sum = 0.0
        val w = DoubleArray(n)
        for (i in 0 until n) {
            w[i] = 1.0 + kotlin.math.ln(1.0 + tree.children[i].items.toDouble())
            sum += w[i]
        }
        var acc = 0.0
        for (i in 0 until n) {
            acc += w[i] / sum
            ends[i] = acc
        }
        var d = 0L
        val ps = mutableListOf<List<String>>()
        for (c in tree.children) {
            val list = mutableListOf<String>()
            val stack = mutableListOf(c)
            while (stack.isNotEmpty()) {
                val x = stack.removeAt(stack.size - 1)
                d++
                list.add(x.absPath(rootPath))
                for (k in x.children) stack.add(k)
            }
            ps.add(list)
        }
        totalDirs = d + 1
        paths = ps
    }

    private val share: Double get() = minOf(1.0, t / DEMO_SCAN_SECONDS)

    override fun advance(dt: Double) {
        if (!frozen && !cancelled) t += dt
    }

    override fun cancel() {
        cancelled = true
    }

    /** Index of the top-level directory being scanned, or the count when all are done. */
    private fun currentIndex(): Int {
        val f = share
        for (i in ends.indices) if (f < ends[i]) return i
        return ends.size
    }

    private fun partOf(i: Int): Double {
        val start = if (i == 0) 0.0 else ends[i - 1]
        val span = ends[i] - start
        return if (span <= 0.0) 1.0 else clamp01((share - start) / span)
    }

    override fun progress(): ScanProgress {
        val f = share
        val state = if (cancelled) ScanState.CANCELLED else if (f >= 1.0) ScanState.DONE else ScanState.RUNNING
        var bytes = tree.looseBytes
        var files = tree.files.toLong()
        val cur = currentIndex()
        for (i in tree.children.indices) {
            val c = tree.children[i]
            if (i < cur) {
                bytes += c.bytes
                files += c.items
            } else if (i == cur) {
                bytes += (c.bytes * partOf(i)).toLong()
                files += (c.items * partOf(i)).toLong()
            }
        }
        var current = ""
        if (cur < paths.size) {
            val ps = paths[cur]
            current = ps[minOf(ps.size - 1, (partOf(cur) * ps.size).toInt())]
        }
        return ScanProgress((totalDirs * f).toLong(), files, bytes, 0L, current, t, state, "")
    }

    override fun result(): ScanNode? = if (!cancelled && share >= 1.0) tree else null

    override fun live(): List<LiveEntry> {
        val out = mutableListOf<LiveEntry>()
        val cur = currentIndex()
        for (i in tree.children.indices) {
            val c = tree.children[i]
            if (i < cur) out.add(LiveEntry(c.name, c.bytes, true, c.rule, c))
            else if (i == cur) out.add(LiveEntry(c.name, (c.bytes * partOf(i)).toLong(), false, c.rule, null))
        }
        return out
    }
}

private fun clamp01(v: Double): Double = if (v < 0.0) 0.0 else if (v > 1.0) 1.0 else v
