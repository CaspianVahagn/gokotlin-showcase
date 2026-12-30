package eva

import eva.hud.Area
import eva.hud.HudFrame
import eva.hud.HudApp
import eva.hud.Ui
import eva.hud.dotGrid
import eva.hud.hexGrid
import eva.hud.squareGrid
import eva.settings.LayoutPreset
import eva.settings.PanelId
import eva.settings.REFRESH_STEPS
import eva.settings.Settings
import eva.settings.normalized
import eva.settings.saveSettings
import eva.sys.Feed
import eva.sys.History
import eva.sys.KillResult
import eva.sys.ProcInfo
import eva.sys.ProcQuery
import eva.sys.ProcRow
import eva.sys.Snapshot
import eva.sys.SortKey
import eva.sys.clampScroll
import eva.sys.queryProcs
import eva.sys.terminate
import eva.theme.Palette
import eva.theme.Themes
import go.github.com.gogpu.ui.event.KeyEvent
import go.github.com.gogpu.ui.event.KeyEscape
import go.github.com.gogpu.ui.event.KeyEnter
import go.github.com.gogpu.ui.event.KeyBackspace
import go.github.com.gogpu.ui.event.KeyDelete
import go.github.com.gogpu.ui.event.KeyUp
import go.github.com.gogpu.ui.event.KeyDown
import go.github.com.gogpu.ui.event.KeyPageUp
import go.github.com.gogpu.ui.event.KeyPageDown
import go.github.com.gogpu.ui.event.KeyHome
import go.github.com.gogpu.ui.event.KeyEnd
import go.github.com.gogpu.ui.event.KeyF1
import go.github.com.gogpu.ui.event.KeyF2
import go.github.com.gogpu.ui.event.KeyF3

/** The modal layer on top of the screen. */
sealed interface Overlay

data class ProcessDetail(val pid: Int) : Overlay

/** Termination, two steps: [step] 1 asks, 2 is the final confirmation. */
data class KillConfirm(val pid: Int, val name: String, val step: Int) : Overlay

data class Notice(val title: String, val lines: List<String>, val ok: Boolean) : Overlay

object SettingsOverlay : Overlay

object HelpOverlay : Overlay

/** One core's load history (clicking a hexagon or tile). */
data class CoreDetail(val core: Int) : Overlay

const val HISTORY = 120

/** Seconds after a sample at which the eased values reach it at the latest (the frames stop then). */
const val EASE_BOUND_S = 0.3

/** Eased values closer than this to the sample jump to it: 0.1 %, the precision of the CPU, memory and swap readouts. */
const val EASE_EPS = 0.001

/** The same for the cores, which show whole percent (hexagons, tiles) and bars: half of one percent. */
const val EASE_EPS_CORE = 0.005

/** What the window shows below the header. */
enum class AppMode { MONITOR, SCAN }

/**
 * The model of the app and its controller. Everything here runs on the UI thread; the sampler
 * goroutine only hands snapshots over through [feed]. Views read this object; event handlers
 * change it and the host redraws.
 */
class App(
    initial: Settings,
    /** Where settings are saved; null: not persisted (screenshot mode, tests). */
    val settingsPath: String?,
    val feed: Feed?,
    val demo: Boolean,
) : HudApp {
    var settings: Settings = initial.normalized()
        private set

    var snap: Snapshot = Snapshot()
        private set
    var samples: Int = 0
        private set

    val cpuHist = History(HISTORY)
    val memHist = History(HISTORY)
    val swapHist = History(HISTORY)
    val netUpHist = History(HISTORY)
    val netDownHist = History(HISTORY)
    val diskReadHist = History(HISTORY)
    val diskWriteHist = History(HISTORY)
    var coreHist: List<History> = emptyList()
        private set

    // Eased display values (the "subtle animation").
    var cpuShown: Double = 0.0
        private set
    var coresShown: List<Double> = emptyList()
        private set
    var memShown: Double = 0.0
        private set
    var swapShown: Double = 0.0
        private set

    var query: ProcQuery = ProcQuery()
        private set
    var rows: List<ProcRow> = emptyList()
        private set
    var scroll: Int = 0
        private set
    var visibleRows: Int = 20
        private set
    var selectedPid: Int = -1
        private set
    var filtering: Boolean = false
        private set
    var overlay: Overlay? = null
        private set

    var mode: AppMode = AppMode.MONITOR
        private set

    /** The Absolute Scan view. */
    val scan = ScanModel(demo)

    /** Animations off: values jump to their targets (screenshot mode). */
    var animate: Boolean = true

    /** Seconds since start, from [tick]. */
    var clock: Double = 0.0
        private set

    var onQuit: () -> Unit = {}
    private var saveDue = -1.0

    /** [clock] when the eased values started towards the current sample. */
    private var easeStart = 0.0
    var lastError: String = ""
        private set

    /** What fails in every sample ([Feed.fault]), "" while sampling works. */
    var sampleFault: String = ""
        private set

    val palette: Palette get() = Themes.byNameOrDefault(settings.theme)

    /** The CPU warning (total above 90 %). */
    val cpuAlert: Boolean get() = cpuShown > 0.9

    // ---- data ----------------------------------------------------------------------------------

    /** Takes a new snapshot into the histories and the table. */
    fun receive(s: Snapshot) {
        snap = s
        samples++
        cpuHist.push(s.cpuTotal)
        memHist.push(s.mem.usedShare)
        swapHist.push(s.mem.swapShare)
        netUpHist.push(s.netUp)
        netDownHist.push(s.netDown)
        diskReadHist.push(s.diskRead)
        diskWriteHist.push(s.diskWrite)
        if (coreHist.size != s.cores.size) coreHist = s.cores.map { History(HISTORY) }
        for (i in s.cores.indices) coreHist[i].push(s.cores[i])
        if (coresShown.size != s.cores.size) coresShown = s.cores
        refreshRows()
    }

    private fun refreshRows() {
        rows = queryProcs(snap.procs, query)
        scroll = clampScroll(scroll, rows.size, visibleRows)
    }

    fun procByPid(pid: Int): ProcInfo? = snap.procs.firstOrNull { it.pid == pid }

    fun isOwn(p: ProcInfo): Boolean = snap.myUid >= 0 && p.uid == snap.myUid

    // ---- HudApp ----------------------------------------------------------------------------------

    override fun colors(): Palette = palette

    override fun view(u: Ui) {
        u.screen(this)
    }

    override fun drawBackground(f: HudFrame, a: Area) {
        val p = f.painter
        val c = f.colors
        when (settings.preset) {
            LayoutPreset.FULL -> p.hexGrid(a, 26f, c.background, c.grid.alpha(0.75))
            LayoutPreset.PROCESS -> p.dotGrid(a, 18f, c.grid.mix(c.frame, 0.35))
            LayoutPreset.MINIMAL -> p.squareGrid(a, 60f, c.grid.mix(c.frame, 0.22))
        }
    }

    override fun tick(dt: Double): Boolean {
        clock += dt
        val f = feed
        if (f != null) {
            sampleFault = f.fault()
            val s = f.take()
            if (s != null) {
                receive(s)
                easeStart = clock
            }
        }
        var moving = false
        // The scan view draws no eased value and no warning, except in the core history over it. Values
        // nobody sees follow the sample at once: no frames for them, and current on the way back.
        val gauges = mode == AppMode.MONITOR || overlay is CoreDetail
        if (!animate || !gauges) {
            cpuShown = snap.cpuTotal
            coresShown = snap.cores
            memShown = snap.mem.usedShare
            swapShown = snap.mem.swapShare
        } else {
            // Exponential easing; at the latest EASE_BOUND_S after the sample the values jump to it.
            val k = if (clock - easeStart >= EASE_BOUND_S) 1.0 else 1.0 - kotlin.math.exp(-7.0 * dt)
            cpuShown = ease(cpuShown, snap.cpuTotal, k, EASE_EPS)
            memShown = ease(memShown, snap.mem.usedShare, k, EASE_EPS)
            swapShown = ease(swapShown, snap.mem.swapShare, k, EASE_EPS)
            var coresMoving = false
            if (!sameValues(coresShown, snap.cores)) {
                val cs = mutableListOf<Double>()
                for (i in snap.cores.indices) cs.add(ease(if (i < coresShown.size) coresShown[i] else 0.0, snap.cores[i], k, EASE_EPS_CORE))
                coresShown = cs
                coresMoving = !sameValues(cs, snap.cores)
            }
            moving = cpuShown != snap.cpuTotal || memShown != snap.mem.usedShare || swapShown != snap.mem.swapShare || coresMoving
        }
        val scanning = mode == AppMode.SCAN && scan.tick(dt, animate)
        if (saveDue >= 0.0 && clock >= saveDue) {
            saveDue = -1.0
            persist()
        }
        // The warning blinks while CPU is above 90 %, which needs frames too.
        val blinking = cpuAlert && mode == AppMode.MONITOR
        val confirming = overlay is KillConfirm
        return moving || blinking || confirming || saveDue >= 0.0 || scanning
    }

    /** One easing step from [from] towards [to]; within [eps] (or at [k] = 1) it lands exactly on [to]. */
    private fun ease(from: Double, to: Double, k: Double, eps: Double): Double {
        if (k >= 1.0 || ((from - to) < eps && (to - from) < eps)) return to
        val next = from + (to - from) * k
        return if ((next - to) < eps && (to - next) < eps) to else next
    }

    private fun sameValues(a: List<Double>, b: List<Double>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (a[i] != b[i]) return false
        return true
    }

    // ---- settings --------------------------------------------------------------------------------

    fun update(s: Settings) {
        val old = settings
        settings = s.normalized()
        if (settings.refreshMs != old.refreshMs) feed?.setRefresh(settings.refreshMs)
        scheduleSave()
    }

    fun setTheme(name: String) = update(settings.copy(theme = name))

    fun cycleTheme() = setTheme(Themes.next(settings.theme).name)

    fun setLayout(p: LayoutPreset) = update(settings.copy(layout = p.id))

    fun togglePanel(p: PanelId) = update(settings.copy(panels = settings.panelsOrDefault.toggled(p)))

    fun setRefresh(ms: Int) = update(settings.copy(refreshMs = ms))

    fun stepRefresh(delta: Int) {
        val i = REFRESH_STEPS.indexOf(settings.refreshMs)
        val j = maxOf(0, minOf(REFRESH_STEPS.size - 1, i + delta))
        setRefresh(REFRESH_STEPS[j])
    }

    fun split(id: String, default: Double): Float = settings.split(id, default).toFloat()

    fun setSplit(id: String, ratio: Float) {
        val m = settings.splits.toMutableMap()
        m[id] = ratio.toDouble()
        settings = settings.copy(splits = m).normalized()
        scheduleSave()
    }

    private fun scheduleSave() {
        if (settingsPath != null) saveDue = clock + 0.6
    }

    private fun persist() {
        val path = settingsPath ?: return
        try {
            saveSettings(path, settings)
            lastError = ""
        } catch (e: Exception) {
            lastError = "SETTINGS NOT SAVED // " + (e.message ?: "")
        }
    }

    /** Writes pending settings now (on quit). */
    fun flush() {
        if (saveDue >= 0.0) {
            saveDue = -1.0
            persist()
        }
    }

    // ---- absolute scan ---------------------------------------------------------------------------

    /** Shows the scan view and starts the scan of ~ unless one is running or done. */
    fun openScan() {
        mode = AppMode.SCAN
        scan.ensureStarted()
    }

    /** Back to the monitor; a running scan is cancelled. */
    fun closeScan() {
        mode = AppMode.MONITOR
        scan.leave()
    }

    fun toggleScan() = if (mode == AppMode.SCAN) closeScan() else openScan()

    private fun scanKey(k: go.github.com.gogpu.ui.event.Key, ch: Char): Boolean {
        // A navigation key during the replay ends it and does nothing else.
        val navigation = k == KeyBackspace || k == KeyEscape || k == KeyEnter || k == KeyUp || k == KeyDown ||
            k == KeyPageUp || k == KeyPageDown || k == KeyHome || k == KeyEnd || ch == 'o' || ch == 'f'
        if (navigation && scan.endReplay()) return true
        when {
            k == KeyBackspace -> scan.up()
            k == KeyEscape -> if (!scan.up()) closeScan()
            ch == 'a' || k == KeyF3 -> closeScan()
            ch == 'r' -> scan.rescan()
            ch == 'o' -> scan.cycleSort()
            ch == 'f' -> scan.showFindings(!scan.findingsTab)
            k == KeyUp -> scan.moveSelection(-1)
            k == KeyDown -> scan.moveSelection(1)
            k == KeyPageUp -> scan.moveSelection(-maxOf(1, scan.visibleRows - 1))
            k == KeyPageDown -> scan.moveSelection(maxOf(1, scan.visibleRows - 1))
            k == KeyHome -> scan.moveSelection(-1_000_000)
            k == KeyEnd -> scan.moveSelection(1_000_000)
            k == KeyEnter -> return scan.openSelected()
            ch == '1' || ch == '2' || ch == '3' -> {
                closeScan()
                setLayout(if (ch == '1') LayoutPreset.FULL else if (ch == '2') LayoutPreset.PROCESS else LayoutPreset.MINIMAL)
            }
            else -> return false
        }
        return true
    }

    // ---- process table ---------------------------------------------------------------------------

    fun sortBy(key: SortKey) {
        query = query.toggled(key)
        refreshRows()
    }

    fun toggleTree() {
        query = query.copy(tree = !query.tree)
        refreshRows()
    }

    fun setFilter(f: String) {
        query = query.copy(filter = f)
        scroll = 0
        refreshRows()
    }

    fun startFilter() {
        filtering = true
    }

    fun scrollBy(rowsDelta: Int) {
        scroll = clampScroll(scroll + rowsDelta, rows.size, visibleRows)
    }

    fun onTableRows(n: Int) {
        visibleRows = n
    }

    fun select(pid: Int) {
        selectedPid = pid
    }

    /** Moves the selection by [delta] rows and keeps it in view. */
    fun moveSelection(delta: Int) {
        if (rows.isEmpty()) return
        var i = rows.indexOfFirst { it.proc.pid == selectedPid }
        i = if (i < 0) 0 else maxOf(0, minOf(rows.size - 1, i + delta))
        selectedPid = rows[i].proc.pid
        if (i < scroll) scroll = i
        if (i >= scroll + visibleRows) scroll = i - visibleRows + 1
        scroll = clampScroll(scroll, rows.size, visibleRows)
    }

    // ---- overlays --------------------------------------------------------------------------------

    fun open(o: Overlay) {
        overlay = o
    }

    fun close() {
        overlay = null
    }

    fun openProcess(pid: Int) {
        selectedPid = pid
        overlay = ProcessDetail(pid)
    }

    /** Step 1 of termination; refused right away for another user's process. */
    fun requestKill(pid: Int) {
        val p = procByPid(pid)
        if (p == null) {
            overlay = Notice("SIGNAL LOST", listOf("PROCESS $pid HAS EXITED"), false)
            return
        }
        if (!isOwn(p)) {
            overlay = Notice("ACCESS DENIED", listOf("PROCESS $pid (${p.name}) BELONGS TO ${p.user.uppercase()}", "ONLY YOUR OWN PROCESSES CAN BE TERMINATED"), false)
            return
        }
        overlay = KillConfirm(pid, p.name, 1)
    }

    /** Step 2, or the signal itself when already on step 2. */
    fun confirmKill() {
        val o = overlay
        if (o !is KillConfirm) return
        if (o.step == 1) {
            overlay = o.copy(step = 2)
            return
        }
        val r = if (demo) KillResult(false, "DEMO MODE // NO SIGNAL SENT TO ${o.pid}") else terminate(o.pid)
        overlay = Notice(if (r.sent) "SIGNAL SENT" else "NO SIGNAL", listOf(r.message, "PROCESS: " + o.name.uppercase()), r.sent)
    }

    // ---- keys ------------------------------------------------------------------------------------

    override fun onKey(e: KeyEvent): Boolean {
        val k = e.key
        val ch = e.rune
        if (filtering) {
            when (k) {
                KeyEscape -> {
                    filtering = false
                    setFilter("")
                }
                KeyEnter -> filtering = false
                KeyBackspace -> if (query.filter.isNotEmpty()) setFilter(query.filter.dropLast(1))
                else -> if (ch.code >= 32 && ch.code != 127) setFilter(query.filter + ch.toString()) else return false
            }
            return true
        }
        val o = overlay
        if (o != null) {
            when {
                k == KeyEscape -> close()
                o is KillConfirm && k == KeyEnter -> confirmKill()
                o is ProcessDetail && (k == KeyDelete || ch == 'k') -> requestKill(o.pid)
                o is SettingsOverlay -> return settingsKey(ch)
                k == KeyEnter -> close()
                else -> return false
            }
            return true
        }
        if (mode == AppMode.SCAN) {
            when {
                k == KeyF1 || ch == '?' -> open(HelpOverlay)
                k == KeyF2 || ch == 's' -> open(SettingsOverlay)
                ch == 'q' -> onQuit()
                ch == 'c' -> cycleTheme()
                else -> return scanKey(k, ch)
            }
            return true
        }
        when {
            k == KeyEscape -> if (query.filter.isNotEmpty()) setFilter("") else return false
            ch == 'a' || k == KeyF3 -> openScan()
            k == KeyF1 || ch == '?' -> open(HelpOverlay)
            k == KeyF2 || ch == 's' -> open(SettingsOverlay)
            ch == 'q' -> onQuit()
            ch == '/' -> startFilter()
            ch == 't' -> toggleTree()
            ch == 'c' -> cycleTheme()
            ch == '1' -> setLayout(LayoutPreset.FULL)
            ch == '2' -> setLayout(LayoutPreset.PROCESS)
            ch == '3' -> setLayout(LayoutPreset.MINIMAL)
            ch == '+' -> stepRefresh(1)
            ch == '-' -> stepRefresh(-1)
            k == KeyUp -> moveSelection(-1)
            k == KeyDown -> moveSelection(1)
            k == KeyPageUp -> moveSelection(-maxOf(1, visibleRows - 1))
            k == KeyPageDown -> moveSelection(maxOf(1, visibleRows - 1))
            k == KeyHome -> moveSelection(-rows.size)
            k == KeyEnd -> moveSelection(rows.size)
            k == KeyEnter -> if (selectedPid >= 0) openProcess(selectedPid) else return false
            k == KeyDelete || ch == 'k' -> if (selectedPid >= 0) requestKill(selectedPid) else return false
            else -> return false
        }
        return true
    }

    override fun onBack(): Boolean {
        if (overlay != null) {
            close()
            return true
        }
        if (mode == AppMode.SCAN) return scan.endReplay() || scan.up()
        return false
    }

    override fun onPointer(x: Float, y: Float, inside: Boolean): Boolean = mode == AppMode.SCAN && scan.pointer(x, y, inside)

    private fun settingsKey(ch: Char): Boolean {
        when (ch) {
            'c' -> cycleTheme()
            '1' -> setLayout(LayoutPreset.FULL)
            '2' -> setLayout(LayoutPreset.PROCESS)
            '3' -> setLayout(LayoutPreset.MINIMAL)
            '+' -> stepRefresh(1)
            '-' -> stepRefresh(-1)
            else -> return false
        }
        return true
    }
}
