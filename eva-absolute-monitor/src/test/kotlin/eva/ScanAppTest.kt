package eva

import eva.hud.Area
import eva.hud.HudHost
import eva.hud.Icon
import eva.hud.Painter
import eva.hud.TextAlign
import eva.hud.TextZone
import eva.hud.Zone
import eva.hud.copyTextAt
import eva.scan.ChipKind
import eva.scan.ScanSort
import eva.scan.DEMO_SCAN_SECONDS
import go.github.com.gogpu.ui.event.newKeyEvent
import go.github.com.gogpu.ui.event.KeyPress
import go.github.com.gogpu.ui.event.KeyEscape
import go.github.com.gogpu.ui.event.Modifiers
import eva.settings.Settings
import eva.theme.Rgb
import kotlin.test.*

/** A painter that draws nothing and counts the calls (the views run their full drawing code). */
private class CountingPainter : Painter {
    var calls = 0
    var texts = mutableListOf<String>()
    override fun fillRect(a: Area, c: Rgb) { calls++ }
    override fun strokeRect(a: Area, c: Rgb, width: Float) { calls++ }
    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, c: Rgb, width: Float) { calls++ }
    override fun fillPolygon(points: FloatArray, c: Rgb) { calls++ }
    override fun strokeCircle(cx: Float, cy: Float, r: Float, c: Rgb, width: Float) { calls++ }
    override fun fillCircle(cx: Float, cy: Float, r: Float, c: Rgb) { calls++ }
    override fun text(s: String, a: Area, size: Float, c: Rgb, align: TextAlign, bold: Boolean) {
        calls++
        texts.add(s)
    }
    override fun fillIcon(icon: Icon, a: Area, c: Rgb) { calls++ }
    override fun pushClip(a: Area) {}
    override fun popClip() {}
}

/** A demo app in the scan view with the simulated scan finished (or frozen at [progress]). */
private fun scanApp(progress: Double = 1.0): Pair<App, HudHost> {
    val app = App(Settings(), null, null, true)
    app.animate = false
    app.scan.frozenAt = progress
    app.openScan()
    app.tick(0.0)
    val host = HudHost(app)
    host.resize(1600f, 940f)
    host.render(CountingPainter(), 0.0)
    return Pair(app, host)
}

@Test
fun theScanFlagsParse() {
    val o = parseArgs(listOf("--scan", "--demo", "--scan-progress", "0.4"))
    assertTrue(o.scan)
    assertEquals(0.4, o.scanProgress)
    assertFailsWith<IllegalArgumentException> { parseArgs(listOf("--scan-progress", "2")) }
    assertFailsWith<IllegalArgumentException> { parseArgs(listOf("--scan-progress", "x")) }
    assertEquals(-1.0, parseArgs(emptyList()).scanProgress)
}

@Test
fun theScanViewBuildsAndDrawsAtEverySize() {
    for (progress in listOf(0.0, 0.5, 1.0)) {
        val (app, host) = scanApp(progress)
        for (size in listOf(Pair(1600f, 940f), Pair(1024f, 700f), Pair(640f, 400f))) {
            host.resize(size.first, size.second)
            val p = CountingPainter()
            host.render(p, 1.0)
            assertTrue(p.calls > 50, "the board draws something at " + size.toString())
        }
        assertEquals(AppMode.SCAN, app.mode)
    }
}

@Test
fun clickingAChipOpensItsLevelAndBackGoesUp() {
    val (app, host) = scanApp()
    val s = app.scan
    val root = s.level!!
    assertNull(root.parent)
    val plan = s.plan!!
    val dev = plan.chips.first { it.entry.name == "development" }
    assertTrue(host.clickAt(dev.body.cx, dev.body.cy))
    assertEquals("development", s.level!!.name)
    host.render(CountingPainter(), 0.1)
    assertTrue(s.plan!!.chips.any { it.entry.stale }, "stale projects show on the drilled-in board")
    assertTrue(app.onBack(), "right click goes up")
    assertSame(root, s.level)
    assertFalse(app.onBack(), "nothing above the root")
    assertEquals(AppMode.SCAN, app.mode)
}

@Test
fun thePointerHighlightsTheChipAndInspectsIt() {
    val (app, host) = scanApp()
    val s = app.scan
    val chip = s.plan!!.chips.first { it.entry.kind == ChipKind.DIR && it.entry.rule != null }
    app.onPointer(chip.body.cx, chip.body.cy, true)
    assertEquals(s.plan!!.chips.indexOf(chip), s.hotChip)
    assertSame(chip.entry.node, s.inspected?.node)
    app.onPointer(-5f, -5f, false)
    assertEquals(-1, s.hotChip)
    assertSame(chip.entry.node, s.inspected?.node, "the inspector keeps the last entry")
    host.render(CountingPainter(), 0.2)
}

@Test
fun scanKeysNavigateSortAndLeave() {
    val (app, _) = scanApp()
    val s = app.scan
    s.moveSelection(1)
    assertEquals(0, s.selected)
    assertTrue(s.openSelected())
    assertNotNull(s.level!!.parent, "entered the largest directory")
    assertTrue(s.up())
    s.cycleSort()
    assertEquals(ScanSort.NAME, s.sort)
    s.showFindings(true)
    val f = s.rows()
    assertTrue(f.isNotEmpty() && f.all { it.rule != null || it.stale })
    s.reveal(f.first { it.stale })
    assertFalse(s.findingsTab)
    assertTrue(s.level!!.children.any { it === s.focus })
    app.closeScan()
    assertEquals(AppMode.MONITOR, app.mode)
    app.openScan()
    assertNotNull(app.scan.level, "a finished scan is kept when the view is left")
}

@Test
fun leavingTheViewCancelsARunningScan() {
    val app = App(Settings(), null, null, true)
    app.scan.frozenAt = 0.3
    app.openScan()
    assertTrue(app.scan.running)
    val first = app.scan.job
    app.closeScan()
    assertNull(app.scan.job, "cancelled and dropped")
    app.openScan()
    assertNotSame(first, app.scan.job, "a new scan on return")
}

@Test
fun suggestedCommandsAreShownForOffendersAndStaleProjects() {
    val (app, _) = scanApp()
    val root = app.scan.level!!
    val gradleCaches = root.child(".gradle")!!.child("caches")!!
    assertEquals("gradle --stop; rm -rf -- '/home/demo/.gradle/caches'", suggestedCommand(app, gradleCaches))
    val shop = root.child("development")!!.child("web-shop")!!
    assertTrue(shop.stale)
    assertEquals("rm -rf -- '/home/demo/development/web-shop/node_modules'", suggestedCommand(app, shop))
    assertNull(suggestedCommand(app, root.child("Documents")!!))
    val tip = entryTooltip(app, eva.entryOf(shop), 0.1, root)
    assertTrue(tip.any { it.startsWith("STALE PROJECT") } && tip.any { it.startsWith("SUGGESTED (NOT RUN)") })
}

@Test
fun ctrlCCopiesTheTooltipOrTheTextUnderThePointerButNotBehindAnOverlay() {
    val texts = listOf(TextZone(Area(0f, 0f, 100f, 20f), "under", 0), TextZone(Area(0f, 0f, 100f, 20f), "on top", 2))
    val tipZone = Zone(Area(200f, 0f, 50f, 50f), null, null, { listOf("A", "B") }, null, false)
    val scrim = Zone(Area(0f, 0f, 1000f, 1000f), null, null, null, null, true)
    assertEquals("A\nB", copyTextAt(listOf(tipZone), texts, 210f, 10f))
    assertEquals("on top", copyTextAt(listOf(tipZone), texts, 10f, 10f))
    // A modal scrim recorded as zone 0 hides texts drawn before it (order 0), not the ones after.
    assertEquals("on top", copyTextAt(listOf(scrim, tipZone), texts, 10f, 10f))
    assertNull(copyTextAt(listOf(scrim, tipZone), listOf(texts[0]), 10f, 10f))
    assertNull(copyTextAt(emptyList(), texts, 500f, 500f))
}

@Test
fun groupedDigits() {
    assertEquals("0", groupDigits(0))
    assertEquals("999", groupDigits(999))
    assertEquals("1,000", groupDigits(1000))
    assertEquals("12,345,678", groupDigits(12345678))
    assertEquals("-1,234", groupDigits(-1234))
}

@Test
fun aRescanLetsGoOfTheOldTree() {
    val (app, host) = scanApp()
    val s = app.scan
    val old = s.level!!
    s.reveal(s.rows().first { it.name == "development" })
    host.render(CountingPainter(), 0.1)
    s.moveSelection(1)
    assertNotNull(s.focus)
    assertNotNull(s.inspected)
    s.rescan()
    assertNull(s.level)
    assertNull(s.focus)
    assertNull(s.inspected)
    assertNull(s.plan)
    assertNull(s.hotRow)
    app.tick(0.0)
    assertTrue(s.level !== old)
    assertTrue(s.rows().none { it.parent === old })
}


// ---- scanning and replay ---------------------------------------------------------------------------

/** A live demo app in the scan view whose walk (simulated, 4 s) has just been started. */
private fun startedScan(): Pair<App, HudHost> {
    val app = App(Settings(), null, null, true)
    app.openScan()
    val host = HudHost(app)
    host.resize(1600f, 940f)
    return Pair(app, host)
}

/** Runs the walk to its end: the first frame of the replay has been drawn. */
private fun replaying(): Pair<App, HudHost> {
    val (app, host) = startedScan()
    for (i in 1..12) host.render(CountingPainter(), i * 0.4)
    assertEquals(0.0, app.scan.replay, 0.5)
    assertTrue(app.scan.replay >= 0.0, "the walk is over, the replay runs")
    return Pair(app, host)
}

@Test
fun theScanningBoardRunsUntilTheWalkIsDoneThenTheReplayThenNoFrames() {
    val app = startedScan().first
    for (i in 1..9) {
        assertTrue(app.tick(0.4), "scanning")
        assertNull(app.scan.level)
    }
    assertTrue(app.tick(0.5), "done: the replay starts")
    assertNotNull(app.scan.level)
    assertEquals(0.0, app.scan.replay)
    assertTrue(app.tick(1.0))
    assertEquals(1.0, app.scan.replay)
    assertTrue(app.tick(1.0))
    assertFalse(app.tick(REPLAY_SECONDS), "the frame that shows the board is the last")
    assertEquals(-1.0, app.scan.replay)
    assertFalse(app.tick(0.033))
}

@Test
fun aShortScanStillShowsTheScanLine() {
    val (app, _) = startedScan()
    assertTrue(app.tick(10.0), "the walk ends at once")
    assertNull(app.scan.level, "not yet: the line has only just started")
    assertTrue(app.tick(SCAN_MIN_SECONDS / 2.0))
    assertNull(app.scan.level)
    app.tick(SCAN_MIN_SECONDS)
    assertNotNull(app.scan.level)
    assertTrue(app.scan.replay >= 0.0)
}

@Test
fun aClickOnTheBoardEndsTheReplay() {
    val (app, host) = replaying()
    assertTrue(host.clickAt(600f, 500f))
    assertEquals(-1.0, app.scan.replay)
    assertNull(app.scan.level!!.parent, "it only ends the replay")
    assertFalse(app.tick(0.033))
}

@Test
fun escapeAndBackEndTheReplayAndStayInTheView() {
    for (escape in listOf(true, false)) {
        val (app, _) = replaying()
        if (escape) assertTrue(app.onKey(newKeyEvent(KeyPress, KeyEscape, ' ', Modifiers(0)))) else assertTrue(app.onBack())
        assertEquals(-1.0, app.scan.replay)
        assertEquals(AppMode.SCAN, app.mode)
    }
}

@Test
fun nothingOnTheBoardCanBePointedAtDuringTheReplay() {
    val (app, host) = replaying()
    host.render(CountingPainter(), 6.0)
    val plan = app.scan.plan!!
    val chip = plan.chips[0]
    assertFalse(app.onPointer(chip.body.cx, chip.body.cy, true))
    assertEquals(-1, app.scan.hotChip)
}

@Test
fun theReplayPaintsTheFinalBoard() {
    val (app, host) = replaying()
    val during = app.scan.plan!!
    val empty = app.scan.emptyPlan(during.area)
    assertEquals(during.cpu, empty.cpu, "the CPU and the bus do not move between the phases")
    assertEquals(during.busX, empty.busX)
    app.scan.endReplay()
    host.render(CountingPainter(), 7.0)
    assertSame(during, app.scan.plan, "same packages at the same places")
    assertTrue(during.chips.all { sweepReaches(during, it.body.y) + 0.75 <= REPLAY_SECONDS }, "every package is painted in time")
}

@Test
fun returningToAScanDoesNotReplayIt() {
    val (app, _) = replaying()
    app.closeScan()
    assertEquals(-1.0, app.scan.replay)
    app.openScan()
    app.tick(0.033)
    assertEquals(-1.0, app.scan.replay)
    assertNotNull(app.scan.level)
}

@Test
fun leavingBeforeAFinishedWalkWasShownDoesNotReplayIt() {
    val (app, _) = startedScan()
    app.tick(10.0)
    assertNull(app.scan.level)
    app.closeScan()
    assertNotNull(app.scan.level)
    app.openScan()
    assertFalse(app.tick(0.033))
    assertEquals(-1.0, app.scan.replay)
}

@Test
fun aRescanPlaysBothPhasesAgain() {
    val (app, _) = replaying()
    app.scan.endReplay()
    app.scan.rescan()
    assertNull(app.scan.level)
    assertTrue(app.tick(0.4))
    for (i in 1..10) app.tick(0.45)
    assertTrue(app.scan.replay >= 0.0)
}

@Test
fun scanProgressMapsBothPhases() {
    val (quarter, _) = scanApp(0.25)
    assertNull(quarter.scan.level)
    assertTrue(quarter.scan.running)
    assertEquals(0.5 * DEMO_SCAN_SECONDS, quarter.scan.scanSeconds)
    val (threeQuarters, _) = scanApp(0.75)
    assertNotNull(threeQuarters.scan.level)
    assertEquals(0.5 * REPLAY_SECONDS, threeQuarters.scan.replay)
    val (full, _) = scanApp(1.0)
    assertNotNull(full.scan.level)
    assertEquals(-1.0, full.scan.replay)
}
