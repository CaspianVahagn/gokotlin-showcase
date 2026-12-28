package eva.scan

import eva.hud.Area
import go.os.FileMode
import go.os.chmod
import go.os.chtimes
import go.os.getuid
import go.os.link
import go.os.mkdirAll
import go.os.symlink
import go.os.truncate
import go.os.writeFile
import go.path.filepath.join
import go.syscall.Stat_t
import go.syscall.lstat
import go.testing.T
import go.time.now as timeNow
import go.time.sleep
import go.time.unix as unixTime
import gokotlin.concurrent.milliseconds
import gokotlin.fs.walk
import kotlin.test.*

private const val MiB = 1024L * 1024L

// ---- classifier --------------------------------------------------------------------------------

private val none = emptyList<String>()
private val pkg = listOf("package.json")

private fun anyMarker(n: String): List<String> = if (n == ".gradle") listOf("settings.gradle.kts") else listOf("Cargo.toml")

@Test
fun aRuleCanNeedSpecificMarkers() {
    assertNull(classify(".gradle", ".gradle", pkg, false, true), "~/.gradle beside a stray ~/package.json")
    assertNotNull(classify("app/.gradle", ".gradle", listOf("build.gradle"), false, true))
    assertNotNull(classify("app/build", "build", pkg, false, true), "build/ takes any marker")
}

@Test
fun homePathsMatchRelativeToTheRoot() {
    assertEquals(Category.JVM, classify(".gradle/caches", "caches", none, false, true)?.category)
    assertEquals(Category.GO, classify("go/pkg/mod", "mod", none, false, true)?.category)
    assertEquals(Category.GENERAL_CACHES, classify(".cache", ".cache", none, false, true)?.category)
    assertEquals(Category.TRASH, classify(".local/share/Trash", "Trash", none, false, true)?.category)
    assertEquals(Category.GODOT, classify(".local/share/godot", "godot", none, false, true)?.category)
    assertNull(classify("x/.gradle/caches", "caches", none, false, true), "home paths only from the root")
    assertNull(classify(".gradle/caches", "caches", none, false, false), "no home rules outside home (the Nix store)")
    assertNull(classify(".gradle", ".gradle", none, false, true), "~/.gradle itself is not listed, and no marker sits in ~")
}

@Test
fun homeRulesApplyInsideAnOffenderNameRulesDoNot() {
    assertEquals(Category.GO, classify(".cache/go-build", "go-build", none, true, true)?.category, "a specific home path inside .cache")
    assertNull(classify("a/node_modules/x/node_modules", "node_modules", none, true, true), "no nested node_modules")
    assertNull(classify("a/node_modules/pkg/build", "build", pkg, true, true))
}

@Test
fun ambiguousNamesNeedAProjectMarker() {
    for (n in listOf("build", "target", "dist", "out", "vendor", ".gradle")) {
        assertNull(classify("p/" + n, n, none, false, true), n + " without a marker")
        assertNotNull(classify("p/" + n, n, anyMarker(n), false, true), n + " beside a marker")
    }
    for (n in listOf("node_modules", ".venv", "venv", "__pycache__", ".next", "coverage", ".godot", "Pods", "DerivedData")) {
        assertNotNull(classify("p/" + n, n, none, false, true), n + " anywhere")
    }
    assertTrue(isProjectMarker("Cargo.toml") && isProjectMarker("project.godot") && isProjectMarker("build.gradle.kts"))
    assertFalse(isProjectMarker("README.md"))
}

@Test
fun theTableHasOneRowPerPatternAndAHintAndACommandEach() {
    val seen = mutableSetOf<String>()
    for (r in OFFENDER_RULES) {
        assertTrue(seen.add(r.kind.name + ":" + r.pattern), "duplicate " + r.pattern)
        assertTrue(r.hint.isNotEmpty() && r.command.isNotEmpty(), r.pattern)
    }
    assertTrue(OFFENDER_RULES.size >= 70)
}

@Test
fun commandsQuoteThePath() {
    assertEquals("'/home/a b/it'\\''s'", shellQuote("/home/a b/it's"))
    val nm = classify("p/node_modules", "node_modules", none, false, true)!!
    assertEquals("rm -rf -- '/home/u/p/node_modules'", nm.commandFor("/home/u/p/node_modules"))
    val go = classify(".cache/go-build", "go-build", none, true, true)!!
    assertEquals("go clean -cache", go.commandFor("/x"))
}

// ---- treemap -----------------------------------------------------------------------------------

@Test
fun squarifiedAreasAreProportionalAndTileTheBox() {
    val a = Area(10f, 20f, 800f, 500f)
    val cases = listOf(
        doubleArrayOf(500.0, 200.0, 120.0, 80.0, 50.0, 30.0, 10.0, 5.0, 4.0, 1.0),
        doubleArrayOf(1.0),
        doubleArrayOf(3.0, 3.0, 3.0, 3.0),
        doubleArrayOf(1000.0, 1.0, 1.0),
    )
    for (vs in cases) {
        val rs = squarify(vs, a)
        assertEquals(vs.size, rs.size)
        var sum = 0.0
        for (i in vs.indices) sum += vs[i]
        var area = 0.0
        for (i in vs.indices) {
            val r = rs[i]
            val want = vs[i] / sum * a.w * a.h
            val got = (r.w * r.h).toDouble()
            assertTrue(kotlin.math.abs(got - want) <= want * 0.01 + 2.0, "area " + i.toString() + ": " + got.toString() + " vs " + want.toString())
            assertTrue(r.x >= a.x - 0.01f && r.y >= a.y - 0.01f && r.right <= a.right + 0.01f && r.bottom <= a.bottom + 0.01f, "inside")
            area += got
            for (k in 0 until i) assertFalse(overlap(rs[k], r), "overlap " + k.toString() + "/" + i.toString())
        }
        assertTrue(kotlin.math.abs(area - a.w * a.h) < 2.0, "tiles the box")
    }
}

@Test
fun squarifyHandlesEmptyAndZero() {
    assertTrue(squarify(DoubleArray(0), Area(0f, 0f, 10f, 10f)).isEmpty())
    val rs = squarify(doubleArrayOf(5.0, 0.0), Area(0f, 0f, 10f, 10f))
    assertEquals(100f, rs[0].w * rs[0].h)
    assertEquals(0f, rs[1].w * rs[1].h)
    val none = squarify(doubleArrayOf(0.0, 0.0), Area(0f, 0f, 10f, 10f))
    assertEquals(0f, none[0].w)
}

@Test
fun squarifyKeepsAspectRatiosModest() {
    val vs = DoubleArray(20) { 20.0 - it }
    for (r in squarify(vs, Area(0f, 0f, 1000f, 600f))) {
        val ratio = if (r.w > r.h) r.w / r.h else r.h / r.w
        assertTrue(ratio < 4.5f, "ratio " + ratio.toString())
    }
}

private fun overlap(a: Area, b: Area): Boolean =
    a.x < b.right - 0.01f && b.x < a.right - 0.01f && a.y < b.bottom - 0.01f && b.y < a.bottom - 0.01f

// ---- board -------------------------------------------------------------------------------------

private fun entries(sizes: List<Long>): List<BoardEntry> {
    val out = mutableListOf<BoardEntry>()
    for (i in sizes.indices) out.add(BoardEntry("d" + i.toString(), sizes[i], ChipKind.DIR, null, null, false, 0, 0))
    return out
}

@Test
fun smallEntriesBecomeOneMiscPackage() {
    val sizes = mutableListOf(1000L, 600L, 300L)
    repeat(40) { sizes.add(1L) }
    val plan = planBoard(entries(sizes), 2000L, Area(0f, 0f, 1200f, 760f))
    val misc = plan.chips.filter { it.entry.kind == ChipKind.MISC }
    assertEquals(1, misc.size)
    assertEquals(40, misc[0].entry.count)
    assertEquals(40L, misc[0].entry.bytes)
    assertEquals(4, plan.chips.size)
    assertTrue(plan.chips.size <= MAX_CHIPS)
}

@Test
fun atMostMaxChipsPackages() {
    val sizes = mutableListOf<Long>()
    repeat(60) { sizes.add(100L) }
    val plan = planBoard(entries(sizes), 6000L, Area(0f, 0f, 2400f, 1600f))
    assertEquals(MAX_CHIPS, plan.chips.size)
    assertEquals(ChipKind.MISC, plan.chips.last().entry.kind)
}

@Test
fun everyPackageGetsAnOrthogonalTraceToTheBusThatAvoidsOtherPackages() {
    val sizes = listOf(900L, 700L, 500L, 400L, 300L, 250L, 200L, 160L, 120L, 100L, 80L, 70L, 60L, 50L)
    val plan = planBoard(entries(sizes), 6000L, Area(0f, 0f, 1180f, 760f))
    assertEquals(plan.chips.size, plan.traces.size, "a trace per package")
    for (t in plan.traces) {
        val pts = t.points
        val body = plan.chips[t.chip].body
        val n = pts.size / 2
        assertTrue(n >= 2)
        // Starts on its own package's edge, ends on the bus.
        val onEdge = (pts[0] == body.x || pts[0] == body.right) && pts[1] >= body.y && pts[1] <= body.bottom ||
            (pts[1] == body.y || pts[1] == body.bottom) && pts[0] >= body.x && pts[0] <= body.right
        assertTrue(onEdge, "pin on the edge of chip " + t.chip.toString())
        assertEquals(plan.busX, pts[2 * n - 2], "ends on the bus")
        for (i in 1 until n) {
            val x1 = pts[2 * i - 2]
            val y1 = pts[2 * i - 1]
            val x2 = pts[2 * i]
            val y2 = pts[2 * i + 1]
            assertTrue(x1 == x2 || y1 == y2, "axis-aligned")
            // No segment crosses the inside of another package.
            for (k in plan.chips.indices) {
                if (k == t.chip) continue
                val b = plan.chips[k].body
                val seg = Area(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2) - minOf(x1, x2) + 0.01f, maxOf(y1, y2) - minOf(y1, y2) + 0.01f)
                assertFalse(overlap(seg, b), "trace of " + t.chip.toString() + " crosses chip " + k.toString())
            }
        }
    }
}

@Test
fun boardPlansAreDeterministic() {
    val sizes = listOf(500L, 300L, 300L, 120L, 7L)
    val a = planBoard(entries(sizes), 1300L, Area(0f, 0f, 1000f, 700f))
    val b = planBoard(entries(sizes), 1300L, Area(0f, 0f, 1000f, 700f))
    for (i in a.chips.indices) assertEquals(a.chips[i].body, b.chips[i].body)
    for (i in a.traces.indices) assertTrue(a.traces[i].points.contentEquals(b.traces[i].points))
    val empty = planBoard(emptyList(), 0L, Area(0f, 0f, 1000f, 700f))
    assertTrue(empty.chips.isEmpty() && empty.traces.isEmpty())
}

// ---- the disk scan on a real tree ----------------------------------------------------------------

private fun file(path: String, size: Long, ageDays: Int, now: Long) {
    writeFile(path, ByteArray(0), FileMode("644".toInt(8)))
    if (size > 0L) truncate(path, size) // sparse: the apparent size without the disk space
    val t = unixTime(now - ageDays.toLong() * 86400L, 0L)
    chtimes(path, t, t)
}

private fun dir(path: String) = mkdirAll(path, FileMode("755".toInt(8)))

private fun waitDone(j: ScanJob): ScanProgress {
    var waited = 0
    while (j.progress().state == ScanState.RUNNING && waited < 20000) {
        sleep(10.milliseconds)
        waited += 10
    }
    return j.progress()
}

/** The apparent size of everything under [root], directory entries included as ncdu counts them (GNU du 9.12 leaves those out), hard links once. */
private fun duApparent(root: String): Long {
    val st = Stat_t()
    lstat(root, st)
    var sum = st.size
    val inodes = mutableSetOf<Long>()
    walk(root) { path, entry ->
        if (path != root) {
            lstat(path, st)
            if (entry.isDir() || st.nlink <= 1UL || inodes.add(st.ino.toLong())) sum += st.size
        }
        null
    }
    return sum
}

@Test
fun diskScanSizesClassifiesAndFindsStaleProjects(t: T) {
    val root = t.tempDir()
    val now = timeNow().unix()
    // An old JavaScript project whose node_modules was touched today: stale all the same.
    dir(join(root, "proj-old", "node_modules", "left-pad"))
    file(join(root, "proj-old", "package.json"), 120L, 30, now)
    file(join(root, "proj-old", "index.js"), 900L, 31, now)
    file(join(root, "proj-old", "node_modules", "left-pad", "index.js"), 60L * MiB, 0, now)
    // A fresh Rust project with a big target/.
    dir(join(root, "proj-new", "target", "debug"))
    dir(join(root, "proj-new", "src"))
    file(join(root, "proj-new", "Cargo.toml"), 200L, 1, now)
    file(join(root, "proj-new", "target", "debug", "app"), 70L * MiB, 1, now)
    // build/ without a marker is not an offender.
    dir(join(root, "notproj", "build"))
    file(join(root, "notproj", "build", "x.o"), 5000L, 40, now)
    // Home rules: .cache, and .cache/go-build inside it.
    dir(join(root, ".cache", "go-build", "ab"))
    file(join(root, ".cache", "go-build", "ab", "obj"), 3000L, 2, now)
    file(join(root, ".cache", "thumb.png"), 400L, 2, now)
    // A stray ~/package.json does not make ~/.gradle a project cache (only a Gradle build file would).
    file(join(root, "package.json"), 30L, 5, now)
    dir(join(root, ".gradle", "caches"))
    // A symlink to a directory is not followed; a hard link counts once.
    symlink(join(root, "proj-old"), join(root, "link"))
    file(join(root, "hard1"), 1000L, 3, now)
    link(join(root, "hard1"), join(root, "hard2"))
    // An unreadable directory is skipped and counted.
    dir(join(root, "locked", "inner"))
    chmod(join(root, "locked"), FileMode(0))
    t.cleanup { chmod(join(root, "locked"), FileMode("755".toInt(8))) }

    val scan = DiskScan(root, true, now)
    scan.start()
    val pr = waitDone(scan)
    assertEquals(ScanState.DONE, pr.state)
    val tree = scan.result()!!
    chmod(join(root, "locked"), FileMode("755".toInt(8)))
    val du = duApparent(root)
    // du sees locked/inner now; the scan could not: it is one directory entry short.
    val inner = Stat_t()
    lstat(join(root, "locked", "inner"), inner)
    val expected = if (getuid() == 0) du else du - inner.size
    assertEquals(expected, tree.bytes, "apparent size, directory entries included")
    assertEquals(tree.bytes, pr.bytes)

    val old = tree.child("proj-old")!!
    assertEquals(2, old.files, "package.json and index.js; node_modules is a directory")
    assertEquals(3L, old.items - old.child("node_modules")!!.items, "two files and the node_modules entry")
    assertEquals(1, old.child("node_modules")!!.child("left-pad")!!.files)
    assertEquals(0, tree.child(".gradle")!!.child("caches")!!.files)
    assertEquals(4, tree.files, "package.json, link, hard1, hard2")
    assertTrue(old.marker)
    assertTrue(old.stale, "untouched 30 days, holds 60 MiB node_modules")
    assertTrue(old.staleDays in 29..31, old.staleDays.toString())
    val nm = old.child("node_modules")!!
    assertEquals("node_modules", nm.rule?.pattern)
    assertTrue(nm.bytes >= 60L * MiB)
    assertTrue(now - old.newest >= 29L * 86400L, "the fresh node_modules does not age the project")
    assertEquals(nm, largestProjectOffender(old))

    val fresh = tree.child("proj-new")!!
    assertFalse(fresh.stale)
    assertEquals(Category.BUILD_OUTPUT, fresh.child("target")?.rule?.category)
    assertNull(fresh.child("src")?.rule)
    assertNull(tree.child("notproj")!!.child("build")!!.rule, "build/ without a marker")

    val cache = tree.child(".cache")!!
    assertEquals(Category.GENERAL_CACHES, cache.rule?.category)
    val gb = cache.child("go-build")!!
    assertEquals(Category.GO, gb.rule?.category)
    assertTrue(gb.inOffender)

    assertNull(tree.child("link"), "the symlink is a file entry, not a directory")
    assertNull(tree.child(".gradle")!!.rule, "~/.gradle beside ~/package.json")
    assertEquals(Category.JVM, tree.child(".gradle")!!.child("caches")!!.rule?.category)
    if (getuid() != 0) assertTrue(tree.unreadable >= 1L, "locked/ is counted")
    assertEquals(nm.bytes + fresh.child("target")!!.bytes + cache.bytes + tree.child(".gradle")!!.child("caches")!!.bytes, reclaimable(tree), "top offenders only")
    val f = findings(tree)
    assertTrue(f.contains(old) && f.contains(nm) && f.contains(gb) && f.contains(cache))
    assertEquals(f.sortedByDescending { it.bytes }.map { it.bytes }, f.map { it.bytes })
}

@Test
fun aMissingRootFails(t: T) {
    val scan = DiskScan(join(t.tempDir(), "nope"), false, 0L)
    scan.start()
    assertEquals(ScanState.FAILED, scan.progress().state)
    assertNull(scan.result())
}

@Test
fun aCancelledScanHasNoResult(t: T) {
    val root = t.tempDir()
    for (i in 0 until 30) dir(join(root, "d" + i.toString(), "e", "f"))
    val scan = DiskScan(root, false, 0L)
    scan.cancel()
    scan.start()
    waitDone(scan)
    assertEquals(ScanState.CANCELLED, scan.progress().state)
    assertNull(scan.result())
}

// ---- demo, totals, navigation --------------------------------------------------------------------

@Test
fun theDemoTreeIsDeterministicAndConsistent() {
    val a = demoTree()
    val b = demoTree()
    assertEquals(a.bytes, b.bytes)
    assertEquals(a.items, b.items)
    // Every directory's size is its own entries plus its subdirectories.
    val stack = mutableListOf(a)
    while (stack.isNotEmpty()) {
        val n = stack.removeAt(stack.size - 1)
        var sub = 0L
        for (c in n.children) {
            sub += c.bytes
            stack.add(c)
        }
        assertEquals(n.bytes - sub, n.looseBytes, n.relPath())
        assertTrue(n.bytes - sub >= 4096L, "its own entry: " + n.relPath())
    }
    val stale = findings(a).filter { it.stale }.map { it.name }.sorted()
    assertEquals(listOf("godot-jam", "ml-notebooks", "old-dashboard", "rust-raytracer", "web-shop"), stale)
    assertFalse(a.child("development")!!.child("eva-absolute-monitor")!!.stale, "touched today")
}

@Test
fun theDemoScanRevealsTheTreeOverTime() {
    val d = DemoScan()
    assertEquals(ScanState.RUNNING, d.progress().state)
    assertNull(d.result())
    var last = -1L
    var steps = 0
    while (d.progress().state == ScanState.RUNNING) {
        val p = d.progress()
        assertTrue(p.bytes >= last, "bytes never go down")
        last = p.bytes
        d.advance(0.25)
        steps++
    }
    assertTrue(steps in 15..17)
    val r = d.result()!!
    assertEquals(r.bytes, d.progress().bytes)
    assertEquals(r.children.size, d.live().size)
    val frozen = DemoScan(0.5)
    frozen.advance(10.0)
    assertEquals(ScanState.RUNNING, frozen.progress().state, "a frozen demo stays put")
}

@Test
fun sortOrdersOfTheSideList() {
    val root = demoTree()
    val bySize = sortedChildren(root, ScanSort.SIZE).map { it.bytes }
    assertEquals(bySize.sortedDescending(), bySize)
    val byName = sortedChildren(root, ScanSort.NAME).map { it.name.lowercase() }
    assertEquals(byName.sorted(), byName)
    val flagged = sortedChildren(root, ScanSort.OFFENDERS)
    assertTrue(flagged[0].rule != null)
    val firstClean = flagged.indexOfFirst { flagRank(it) == 0 }
    for (i in firstClean until flagged.size) assertEquals(0, flagRank(flagged[i]))
}
