package eva

import eva.settings.LayoutPreset
import eva.settings.PanelId
import eva.settings.Settings
import eva.sys.DemoSource
import eva.sys.NetIface
import eva.sys.SortKey
import eva.sys.Snapshot
import eva.settings.loadSettings
import go.path.filepath.join
import go.testing.T
import gokotlin.fs.readTextOrNull
import kotlin.test.*

private fun demoApp(): App {
    val app = App(Settings(), null, null, true)
    val src = DemoSource()
    repeat(10) { app.receive(src.sample()) }
    return app
}

@Test
fun argumentsParse() {
    val o = parseArgs(listOf("--screenshot", "out.png", "--theme", "kanagawa", "--layout", "process", "--size", "1280x800", "--hover", "10,20", "--click", "1,2", "--click", "3,4", "--demo", "--overlay", "kill"))
    assertEquals("out.png", o.screenshot)
    assertEquals("kanagawa", o.theme)
    assertEquals("process", o.layout)
    assertEquals(1280, o.width)
    assertEquals(800, o.height)
    assertEquals(10f, o.hoverX)
    assertEquals(20f, o.hoverY)
    assertEquals(listOf(Pair(1f, 2f), Pair(3f, 4f)), o.clicks)
    assertTrue(o.demo)
    assertEquals("kill", o.overlay)
    assertEquals(Options(), parseArgs(emptyList()))
}

@Test
fun badArgumentsSayWhy() {
    for (bad in listOf(listOf("--theme", "solarized"), listOf("--layout"), listOf("--size", "10x10"), listOf("--size", "big"), listOf("--overlay", "x"), listOf("--frobnicate"))) {
        val e = assertFailsWith<IllegalArgumentException> { parseArgs(bad) }
        assertTrue((e.message ?: "").isNotEmpty(), bad.toString())
    }
}

@Test
fun commandLineOverridesSavedSettings() {
    val saved = Settings(theme = "rosepine", layout = "minimal", refreshMs = 500)
    val s = effectiveSettings(saved, Options(theme = "kanagawa"))
    assertEquals("kanagawa", s.theme)
    assertEquals("minimal", s.layout)
    assertEquals(500, s.refreshMs)
}

@Test
fun wrapBreaksAtSpacesAndCutsLongWords() {
    // Widths from the font itself, so the test holds for any font.
    val w = eva.hud.textWidth("aaa bbb", 10f)
    assertEquals(listOf("aaa bbb", "ccc"), eva.hud.wrapText("aaa bbb ccc", w, 10f))
    val five = eva.hud.textWidth("abcde", 10f)
    assertEquals("abcde", eva.hud.wrapText("abcdefghijk", five, 10f)[0], "a long word is cut where it reaches the edge")
    for (l in eva.hud.wrapText("abcdefghijk", five, 10f)) assertTrue(eva.hud.textWidth(l, 10f) <= five)
    assertEquals(listOf(""), eva.hud.wrapText("", 50f, 10f))
    assertEquals(listOf("警告", "警告"), eva.hud.wrapText("警告警告", eva.hud.textWidth("警告", 10f), 10f), "runes, not bytes")
}

@Test
fun interfaceSummaryNamesTheBusiest() {
    assertEquals("NO LINK", interfaceSummary(emptyList()))
    assertEquals("ETH0", interfaceSummary(listOf(NetIface("eth0", 1.0, 1.0, 0, 0))))
    assertEquals("WLAN0 +1", interfaceSummary(listOf(NetIface("eth0", 1.0, 1.0, 0, 0), NetIface("wlan0", 9.0, 1.0, 0, 0))))
}

@Test
fun killNeedsTwoConfirmationsAndOnlyOwnProcesses() {
    val app = demoApp()
    val own = app.rows.first { app.isOwn(it.proc) }.proc
    val other = app.rows.first { !app.isOwn(it.proc) }.proc
    app.requestKill(other.pid)
    val denied = app.overlay
    assertTrue(denied is Notice && !denied.ok && denied.title == "ACCESS DENIED")
    app.requestKill(own.pid)
    assertEquals(KillConfirm(own.pid, own.name, 1), app.overlay)
    app.confirmKill()
    assertEquals(KillConfirm(own.pid, own.name, 2), app.overlay)
    app.confirmKill()
    val done = app.overlay
    assertTrue(done is Notice && !done.ok, "demo mode never sends a signal")
    app.close()
    assertNull(app.overlay)
    app.requestKill(999_999)
    assertEquals("SIGNAL LOST", (app.overlay as Notice).title)
}

@Test
fun sortingFilteringAndScrollingTheTable() {
    val app = demoApp()
    app.sortBy(SortKey.CPU)
    assertFalse(app.query.descending, "clicking the current key reverses it")
    app.sortBy(SortKey.NAME)
    assertEquals(SortKey.NAME, app.query.sort)
    val names = app.rows.map { it.proc.name.lowercase() }
    assertEquals(names.sorted(), names)
    app.setFilter("pipewire")
    assertTrue(app.rows.isNotEmpty() && app.rows.all { it.proc.name.contains("pipewire") || it.proc.cmdline.contains("pipewire") })
    app.setFilter("")
    app.onTableRows(10)
    app.scrollBy(1000)
    assertEquals(app.rows.size - 10, app.scroll)
    app.scrollBy(-1000)
    assertEquals(0, app.scroll)
}

@Test
fun settingsActionsUpdateTheModel() {
    val app = demoApp()
    app.cycleTheme()
    assertEquals("rosepine", app.settings.theme)
    assertEquals("rosepine", app.colors().name)
    app.setLayout(LayoutPreset.MINIMAL)
    assertEquals(LayoutPreset.MINIMAL, app.settings.preset)
    app.togglePanel(PanelId.NETWORK)
    assertFalse(app.settings.panelsOrDefault.network)
    app.stepRefresh(1)
    assertEquals(2000, app.settings.refreshMs)
    app.stepRefresh(-1)
    app.stepRefresh(-1)
    assertEquals(500, app.settings.refreshMs)
    app.setSplit("full.h", 0.99f)
    assertEquals(0.9f, app.split("full.h", 0.5), "ratios are kept in 0.1..0.9")
}

@Test
fun everyLayoutAndOverlayBuildsAndLaysOut() {
    val app = demoApp()
    for (preset in LayoutPreset.values()) {
        app.setLayout(preset)
        for (o in listOf<Overlay?>(null, SettingsOverlay, HelpOverlay, CoreDetail(3), ProcessDetail(app.rows[0].proc.pid), KillConfirm(1, "x", 2), Notice("T", listOf("a"), true))) {
            if (o == null) app.close() else app.open(o)
            for (size in listOf(Pair(1600f, 940f), Pair(900f, 600f), Pair(400f, 300f))) {
                val root = eva.hud.layoutRoot(eva.hud.ui { app.view(this) }, eva.hud.Area(0f, 0f, size.first, size.second))
                assertEquals(size.first, root.area.w)
            }
        }
    }
}

@Test
fun settingsChangesAreSavedAfterAPauseAndOnQuit(t: T) {
    val path = join(t.tempDir(), "eva-absolute-monitor", "settings.json")
    val app = App(Settings(), path, null, true)
    app.setTheme("kanagawa")
    app.tick(0.1)
    assertNull(readTextOrNull(path), "not yet: changes are batched for 0.6 s")
    app.setLayout(LayoutPreset.PROCESS)
    app.tick(0.7)
    val saved = loadSettings(path)
    assertEquals("kanagawa", saved.theme)
    assertEquals("process", saved.layout)
    app.setSplit("process.h", 0.6f)
    app.flush()
    assertEquals(0.6f, loadSettings(path).split("process.h", 0.5).toFloat(), "flush on quit writes what is pending")
}

/** A live app in the scan view whose demo scan is over, and a sample that differs from what the gauges show. */
private fun appWithFinishedScan(path: String? = null): Pair<App, Snapshot> {
    val app = App(Settings(), path, null, true)
    val source = DemoSource()
    app.receive(source.sample())
    app.scan.frozenAt = 1.0
    app.openScan()
    app.tick(0.5)
    return Pair(app, source.sample())
}

@Test
fun aRunningScanNeedsFrames() {
    val app = App(Settings(), null, null, true)
    app.openScan()
    repeat(5) { assertTrue(app.tick(0.033), "the loading board is animated") }
}

@Test
fun aFinishedScanNeedsNoFrames() {
    val (app, next) = appWithFinishedScan()
    assertFalse(app.tick(0.033))
    app.receive(next.copy(cpuTotal = 0.95))
    assertFalse(app.tick(0.033), "no easing and no blinking for gauges the scan view does not draw")
    assertEquals(0.95, app.cpuShown, "they follow the sample all the same")
}

@Test
fun backOnTheMonitorTheGaugesAreCurrentAndEaseOn() {
    val (app, next) = appWithFinishedScan()
    app.receive(next.copy(cpuTotal = 0.5))
    app.tick(0.033)
    app.closeScan()
    app.tick(0.033)
    assertEquals(0.5, app.cpuShown)
    assertEquals(app.snap.mem.usedShare, app.memShown)
    assertEquals(app.snap.cores, app.coresShown)
    val fresh = App(Settings(), null, null, true)
    fresh.receive(next.copy(cpuTotal = 0.8))
    assertTrue(fresh.tick(0.033), "the monitor eases towards a new sample")
    assertTrue(fresh.cpuShown < 0.8)
}

@Test
fun theCoreHistoryOverTheScanViewStillEases() {
    val next = DemoSource().sample()
    // A new app: its clock is still inside the easing time of the sample.
    val fresh = App(Settings(), null, null, true)
    fresh.scan.frozenAt = 1.0
    fresh.openScan()
    fresh.open(CoreDetail(0))
    fresh.receive(next)
    assertTrue(fresh.tick(0.033))
}

@Test
fun theSettingsAreSavedFromAnIdleScanView(t: T) {
    val path = join(t.tempDir(), "settings.json")
    val (app, _) = appWithFinishedScan(path)
    app.setTheme("kanagawa")
    assertTrue(app.tick(0.1), "frames until the save")
    assertNull(readTextOrNull(path))
    app.tick(0.6)
    assertEquals("kanagawa", loadSettings(path).theme)
    assertFalse(app.tick(0.033))
}
