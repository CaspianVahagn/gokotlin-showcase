@file:GoBlankImport("github.com/gogpu/gg/gpu")

package eva

import eva.hud.HudHost
import eva.hud.registerHudFonts
import eva.settings.LayoutPreset
import eva.settings.Settings
import eva.settings.defaultSettingsPath
import eva.settings.formerSettingsPath
import eva.settings.loadSettings
import eva.settings.normalized
import eva.sys.DemoSource
import eva.sys.Feed
import eva.sys.Source
import eva.sys.SystemSource
import eva.theme.Themes
import gokotlin.GoBlankImport
import gokotlin.concurrent.milliseconds
import go.github.com.gogpu.gogpu.defaultConfig
import go.github.com.gogpu.gogpu.newApp
import go.github.com.gogpu.ui.app.new as newUiApp
import go.github.com.gogpu.ui.app.withEventSource
import go.github.com.gogpu.ui.app.withPlatformProvider
import go.github.com.gogpu.ui.app.withWindowProvider
import go.github.com.gogpu.ui.desktop.run as desktopRun
import go.github.com.gogpu.ui.offscreen.newRenderer
import go.image.png.encode
import go.github.com.gogpu.gg.closeAccelerator
import go.os.create
import go.os.exit
import go.os.stderr
import go.fmt.fprintln
import go.time.sleep
import go.os.getenv
import go.runtime.debug.setGCPercent
import go.runtime.debug.freeOSMemory

/** Command-line options. */
data class Options(
    val screenshot: String? = null,
    val theme: String? = null,
    val layout: String? = null,
    val width: Int = 1600,
    val height: Int = 940,
    val overlay: String? = null,
    val hoverX: Float = -1f,
    val hoverY: Float = -1f,
    val clicks: List<Pair<Float, Float>> = emptyList(),
    val demo: Boolean = false,
    val config: String? = null,
    val help: Boolean = false,
    val scan: Boolean = false,
    val scanProgress: Double = -1.0,
)

val OVERLAYS: List<String> = listOf("process", "kill", "kill2", "settings", "help", "core", "notice")

const val USAGE = """usage: eva-absolute-monitor [options]
  --demo                 simulated, deterministic data instead of the real system
  --theme NAME           default | rosepine | kanagawa (overrides the saved setting)
  --layout NAME          full | process | minimal (overrides the saved setting)
  --size WxH             window or screenshot size (default 1600x940)
  --config PATH          settings file (default: ~/.config/eva-absolute-monitor/settings.json)
  --scan                 open the Absolute Scan view (disk usage of ~, read-only) at start
  --screenshot OUT.png   render one frame offscreen to OUT.png and exit
    --overlay NAME       with --screenshot: process | kill | kill2 | settings | help | core | notice
    --hover X,Y          with --screenshot: pointer position (shows hover state and tooltips)
    --click X,Y          with --screenshot: click there first (repeatable)
    --scan-progress P    with --scan --demo --screenshot: freeze the simulated scan at P (0..1); below 0.5 the
                         walk is at 2P, from 0.5 the board is painted to (P - 0.5) * 2, 1 is the finished board"""

/** Parses [args]; throws IllegalArgumentException with a one-line reason. */
fun parseArgs(args: List<String>): Options {
    var o = Options()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        val next: String? = if (i + 1 < args.size) args[i + 1] else null
        var used = 1
        when (a) {
            "--screenshot" -> {
                o = o.copy(screenshot = need(a, next))
                used = 2
            }
            "--theme" -> {
                val t = need(a, next)
                if (Themes.byName(t) == null) throw IllegalArgumentException("unknown theme '$t' (" + Themes.names.joinToString(", ") + ")")
                o = o.copy(theme = t)
                used = 2
            }
            "--layout" -> {
                val l = need(a, next)
                if (LayoutPreset.byId(l) == null) throw IllegalArgumentException("unknown layout '$l' (full, process, minimal)")
                o = o.copy(layout = l)
                used = 2
            }
            "--size" -> {
                val (w, h) = parsePair(need(a, next), 'x')
                if (w < 320f || h < 240f || w > 8192f || h > 8192f) throw IllegalArgumentException("--size must be between 320x240 and 8192x8192")
                o = o.copy(width = w.toInt(), height = h.toInt())
                used = 2
            }
            "--overlay" -> {
                val v = need(a, next)
                if (v !in OVERLAYS) throw IllegalArgumentException("unknown overlay '$v' (" + OVERLAYS.joinToString(", ") + ")")
                o = o.copy(overlay = v)
                used = 2
            }
            "--hover" -> {
                val (x, y) = parsePair(need(a, next), ',')
                o = o.copy(hoverX = x, hoverY = y)
                used = 2
            }
            "--click" -> {
                o = o.copy(clicks = o.clicks + parsePair(need(a, next), ','))
                used = 2
            }
            "--config" -> {
                o = o.copy(config = need(a, next))
                used = 2
            }
            "--scan-progress" -> {
                val v = need(a, next).toDoubleOrNull()
                if (v == null || v < 0.0 || v > 1.0) throw IllegalArgumentException("--scan-progress must be a number from 0 to 1")
                o = o.copy(scanProgress = v)
                used = 2
            }
            "--scan" -> o = o.copy(scan = true)
            "--demo" -> o = o.copy(demo = true)
            "-h", "--help" -> o = o.copy(help = true)
            else -> throw IllegalArgumentException("unknown argument '$a'")
        }
        i += used
    }
    return o
}

private fun need(name: String, value: String?): String = value ?: throw IllegalArgumentException("$name needs a value")

/** `1600x940` or `120,40` into two numbers. */
fun parsePair(s: String, sep: Char): Pair<Float, Float> {
    val parts = s.split(sep)
    if (parts.size != 2) throw IllegalArgumentException("'$s' is not of the form A${sep}B")
    val a = parts[0].trim().toDoubleOrNull()
    val b = parts[1].trim().toDoubleOrNull()
    if (a == null || b == null) throw IllegalArgumentException("'$s' is not of the form A${sep}B")
    return Pair(a.toFloat(), b.toFloat())
}

/** The settings for this run: the saved ones with the command-line overrides on top. */
fun effectiveSettings(saved: Settings, o: Options): Settings {
    var s = saved
    val theme = o.theme
    val layout = o.layout
    if (theme != null) s = s.copy(theme = theme)
    if (layout != null) s = s.copy(layout = LayoutPreset.byId(layout)?.id ?: layout)
    return s.normalized()
}

fun main(args: Array<String>) {
    val o = try {
        parseArgs(args.toList())
    } catch (e: IllegalArgumentException) {
        fprintln(stderr, "eva-absolute-monitor: " + (e.message ?: "bad arguments"))
        fprintln(stderr, USAGE)
        exit(2)
        return
    }
    if (o.help) {
        println(USAGE)
        return
    }
    registerHudFonts()
    val source: Source = if (o.demo) DemoSource() else SystemSource()
    val shot = o.screenshot
    if (shot != null) {
        screenshot(o, source, shot)
        return
    }
    val path = o.config ?: defaultSettingsPath()
    val former = if (o.config == null) formerSettingsPath() else null
    val saved = loadSettings(path, former) { msg -> fprintln(stderr, "eva-absolute-monitor: " + msg) }
    val settings = effectiveSettings(saved, o)
    val feed = Feed(source, settings.refreshMs)
    val app = App(settings, path, feed, o.demo)
    if (o.demo) warmUp(app, source, 60)
    if (o.scan) app.openScan()
    runWindow(app, feed, o)
}

private fun runWindow(app: App, feed: Feed, o: Options) {
    val g = newApp(defaultConfig().withTitle("REACTOR CORE // SYSTEM MONITOR").withSize(o.width, o.height))
    val ui = newUiApp(withWindowProvider(g), withPlatformProvider(g), withEventSource(g.eventSource()))
    val host = HudHost(app)
    host.redrawHook = { g.requestRedraw() }
    applyGcPercent()
    app.scan.onGarbage = {
        go {
            // A cancelled walker still finishes the directory it is in.
            sleep(500.milliseconds)
            freeOSMemory()
        }
    }
    feed.onSample = { host.invalidate() }
    app.onQuit = {
        app.flush()
        g.quit()
    }
    ui.setRoot(host)
    feed.start()
    desktopRun(g, ui)
    app.flush()
}

/**
 * GOGC of the window: the heap may grow to 1.4 times what is live before a collection, not to twice. A scan
 * tree stays live (some 60 MiB for 450,000 directories), so this is what bounds the garbage beside it.
 * There is no soft memory limit: one near or below the live heap, which depends on the window, the view and
 * the size of the home directory, makes the GC run without pause (it did: several cores after a scan).
 */
const val GC_PERCENT = 40

/** Sets [GC_PERCENT], unless GOGC is set in the environment. GOMEMLIMIT there works as in any Go program. */
fun applyGcPercent() {
    if (getenv("GOGC") != "") return
    setGCPercent(GC_PERCENT)
}

/** Fills the histories: [n] samples at once for the demo, a few real ones 300 ms apart otherwise. */
private fun warmUp(app: App, source: Source, n: Int) {
    if (source is DemoSource) {
        repeat(n) { app.receive(source.sample()) }
        return
    }
    app.receive(source.sample())
    repeat(4) {
        sleep(300.milliseconds)
        app.receive(source.sample())
    }
}

private fun screenshot(o: Options, source: Source, out: String) {
    // gogpu/ui's offscreen renderer reads the gg image without flushing queued GPU shapes, so with
    // gg/gpu imported (for the window) a screenshot comes out empty: render on the CPU instead.
    closeAccelerator()
    val cfg = o.config
    val settings = effectiveSettings(if (cfg != null) loadSettings(cfg) else Settings(), o)
    val app = App(settings, null, null, o.demo)
    app.animate = false
    warmUp(app, source, HISTORY)
    app.tick(0.0)
    if (o.scan) {
        // The demo scan is complete unless a progress is asked for; a real scan is waited for (read-only walk of ~).
        if (o.demo) app.scan.frozenAt = if (o.scanProgress >= 0.0) o.scanProgress else 1.0
        app.openScan()
        if (!o.demo) waitForScan(app)
        app.tick(0.0)
    }
    val host = HudHost(app)
    host.resize(o.width.toFloat(), o.height.toFloat())
    val r = newRenderer(o.width, o.height)
    r.render(host)
    for ((x, y) in o.clicks) {
        host.clickAt(x, y)
        r.render(host)
    }
    openOverlay(app, o.overlay)
    if (o.hoverX >= 0f) {
        host.mouseX = o.hoverX
        host.mouseY = o.hoverY
        host.hasMouse = true
        app.onPointer(o.hoverX, o.hoverY, true)
    }
    r.render(host)
    val f = create(out)
    encode(f, r.image())
    f.close()
    println("eva-absolute-monitor: wrote " + out)
}

/** Blocks until the scan of the screenshot is done, then prints what it measured (for comparing with `du`). */
private fun waitForScan(app: App) {
    val j = app.scan.job ?: return
    while (j.progress().state == eva.scan.ScanState.RUNNING) sleep(50.milliseconds)
    val p = j.progress()
    println(
        "eva-absolute-monitor: scan of " + j.rootPath + ": " + p.state.name + " in " + eva.sys.fixed(p.seconds, 2) + " s, " +
            p.dirs.toString() + " dirs, " + p.files.toString() + " files, " + p.bytes.toString() + " bytes, " + p.unreadable.toString() + " unreadable",
    )
}

/** Opens the overlay named on the command line, on a process of the current user where it needs one. */
private fun openOverlay(app: App, name: String?) {
    if (name == null) return
    val own = app.rows.firstOrNull { app.isOwn(it.proc) }?.proc ?: app.rows.firstOrNull()?.proc
    when (name) {
        "process" -> if (own != null) app.openProcess(own.pid)
        "kill" -> if (own != null) {
            app.select(own.pid)
            app.requestKill(own.pid)
        }
        "kill2" -> if (own != null) {
            app.select(own.pid)
            app.requestKill(own.pid)
            app.confirmKill()
        }
        "settings" -> app.open(SettingsOverlay)
        "help" -> app.open(HelpOverlay)
        "core" -> {
            var best = 0
            for (i in app.snap.cores.indices) if (app.snap.cores[i] > app.snap.cores[best]) best = i
            app.open(CoreDetail(best))
        }
        "notice" -> app.open(Notice("SIGNAL SENT", listOf("SIGTERM SENT // PID 4242", "PROCESS: DEMO"), true))
    }
}
