package eva

import eva.sys.NetIface

import eva.hud.*
import eva.settings.LayoutPreset
import eva.sys.ProcRow
import eva.sys.SortKey
import eva.sys.fixed
import eva.sys.formatBytes
import eva.sys.formatRate
import eva.sys.formatUptime
import eva.theme.Role
import eva.theme.Role.*
import eva.theme.levelRole

/** CPU: the hex cluster of cores, the total, per-core tiles and the history graph. [compact]: tiles and graph only. */
fun Ui.cpuPanel(app: App, compact: Boolean, vararg style: Style) {
    val cpu = app.cpuShown
    panel("REACTOR CORE // CPU ABSOLUTE MONITOR", *style, info = app.snap.cpuModel.uppercase()) {
        if (compact) {
            row(gap(10), h(40)) {
                readout("SYNC RATE", pct1(cpu), w(110), role = levelRole(cpu), big = true)
                readout("PATTERN", patternFor(cpu), grow, role = levelRole(cpu))
            }
            coreTiles(app.coresShown, minCell = 46)
            graph(listOf(Series("CPU", app.cpuHist, Ok)), grow, minH(40), max = 1.0, format = { pct0(it) })
        } else {
            row(grow, gap(10)) {
                hexCluster(app.coresShown, cpu, grow, minW(200), onCore = { i -> app.open(CoreDetail(i)) })
                col(w(232), gap(8)) {
                    row(gap(10), h(40)) {
                        readout("SYNC RATE", pct1(cpu), w(110), role = levelRole(cpu), big = true)
                        readout("PATTERN", patternFor(cpu), grow, role = levelRole(cpu))
                    }
                    coreTiles(app.coresShown, minCell = 54)
                    spacer(grow)
                }
            }
            graph(listOf(Series("CPU", app.cpuHist, Ok)), h(64), max = 1.0, format = { pct0(it) })
        }
    }
}

fun patternFor(v: Double): String = if (v >= 0.9) "CRITICAL" else if (v >= 0.6) "ELEVATED" else "NOMINAL"

/** The memory cells of the tilted-bar matrix: available first (ok), reclaimable cache (warn), used (danger). */
fun memoryCells(app: App, n: Int): List<BarCell> {
    val m = app.snap.mem
    val total = m.total
    val cellBytes = if (n > 0) total / n else 0L
    val usedShare = app.memShown
    val cache = if (total > 0) (m.cached + m.buffers).toDouble() / total else 0.0
    val freeCells = ((1.0 - usedShare - cache) * n + 0.5).toInt().coerceIn(0, n)
    val cacheCells = (cache * n + 0.5).toInt().coerceIn(0, n - freeCells)
    val border = (n * 0.15 + 0.5).toInt()
    val out = mutableListOf<BarCell>()
    for (i in 0 until n) {
        val role = if (i < freeCells) Ok else if (i < freeCells + cacheCells) Warn else Danger
        val state = when (role) {
            Ok -> "STATE: FREE"
            Warn -> "STATE: CACHE (RECLAIMABLE)"
            else -> "STATE: IN USE"
        }
        val label = "D" + (if (i + 1 < 10) "0" else "") + (i + 1).toString()
        out.add(
            BarCell(
                label, role,
                listOf(label + " // " + formatBytes(cellBytes), state, "RANGE " + formatBytes(cellBytes * i) + " – " + formatBytes(cellBytes * (i + 1))),
                if (i == border) "BORDER LINE" else "",
            ),
        )
    }
    return out
}

fun Ui.memoryPanel(app: App, compact: Boolean, vararg style: Style) {
    val m = app.snap.mem
    panel("SYNC MATRIX // SYSTEM RAM ABSOLUTE MONITOR", *style, info = pct1(app.memShown)) {
        tiltedBars(memoryCells(app, if (compact) 32 else 60), grow, minH(60))
        grid(gridCols(autoFit(150)), gap(6)) {
            readout("IN USE", formatBytes(m.used), role = Danger)
            readout("AVAILABLE", formatBytes(m.available))
            readout("CACHE", formatBytes(m.cached + m.buffers), role = Warn)
            readout("SHARED", formatBytes(m.shared))
            readout("SWAP", formatBytes(m.swapUsed) + " / " + formatBytes(m.swapTotal), role = levelRole(m.swapShare))
            readout("TOTAL", formatBytes(m.total), role = Text)
        }
        if (!compact) {
            row(gap(12)) {
                sparkline("USED RAM GRAPH", app.memHist, Danger, 1.0, grow)
                sparkline("SWAP GRAPH", app.swapHist, Warn, 1.0, grow)
            }
        }
    }
}

fun Ui.statusPanel(app: App, vararg style: Style) {
    val s = app.snap
    panel("STATUS // SYSTEM", *style) {
        row(grow, gap(8)) {
            segmentMeter(app.cpuShown, "CPU", w(24))
            segmentMeter(app.memShown, "MEM", w(24))
            col(grow, gap(6)) {
                readout("UPTIME", formatUptime(s.uptime), role = Accent)
                readout("LOAD 1 / 5 / 15", fixed(s.load1, 2) + " " + fixed(s.load5, 2) + " " + fixed(s.load15, 2))
                readout("ENTITIES", s.procs.size.toString() + " PROC // " + s.procs.sumOf { it.threads }.toString() + " THR")
                readout("CORES", s.cores.size.toString() + " LOGICAL", role = Text)
                spacer(grow)
                row(h(22), gap(4)) {
                    stripes(3, Danger, w(40))
                    chevrons(3, Ok, grow)
                }
            }
        }
        warningBlock(app.cpuAlert, blinkOn(app), h(70))
    }
}

/** The status panel squeezed into one row (process focus). */
fun Ui.statusStrip(app: App, vararg style: Style) {
    val s = app.snap
    row(chamfer(10), p(8), gap(10), *style) {
        warningBlock(app.cpuAlert, blinkOn(app), w(110))
        readout("UPTIME", formatUptime(s.uptime), grow, role = Accent)
        readout("LOAD 1M", fixed(s.load1, 2), grow)
        readout("ENTITIES", s.procs.size.toString(), grow, role = Text)
    }
}

fun blinkOn(app: App): Boolean = !app.animate || (app.clock % 0.8) < 0.4

fun Ui.networkPanel(app: App, vararg style: Style) {
    val s = app.snap
    panel("UPLINK // NETWORK TRAFFIC", *style, info = interfaceSummary(s.net)) {
        row(gap(10), h(40)) {
            readout("DOWNLINK", formatRate(s.netDown), w(150), big = true)
            readout("UPLINK", formatRate(s.netUp), w(150), role = Info, big = true)
            col(grow, gap(4)) {
                chevrons(4, if (s.netDown > 1024.0) Ok else Grid, h(14))
                chevrons(4, if (s.netUp > 1024.0) Info else Grid, h(14), right = false)
            }
        }
        graph(
            listOf(Series("DOWN", app.netDownHist, Ok), Series("UP", app.netUpHist, Info)),
            grow, minH(40), format = { formatRate(it) },
        )
    }
}

fun Ui.storagePanel(app: App, vararg style: Style) {
    val s = app.snap
    panel("STORAGE // CAPACITY", *style, info = "R " + formatRate(s.diskRead) + "  W " + formatRate(s.diskWrite)) {
        for (d in s.disks) {
            val share = d.share
            row(h(16), gap(8), itemsCenter, tooltip = {
                listOf(d.mount, d.device + " // " + d.fsType.uppercase(), formatBytes(d.used) + " / " + formatBytes(d.total), pct1(share))
            }) {
                text(d.mount, w(120), textSm, fg(Text))
                tiltedMeter(share, levelRole(share, 0.75, 0.9), grow, h(12))
                text(pct0(share), w(44), textSm, textRight, fg(levelRole(share, 0.75, 0.9)))
            }
        }
        graph(
            listOf(Series("READ", app.diskReadHist, Ok), Series("WRITE", app.diskWriteHist, Warn)),
            grow, minH(36), format = { formatRate(it) },
        )
    }
}

/** The process table: filter line, sortable headers, a virtual list that fills the height. */
fun Ui.processPanel(app: App, vararg style: Style) {
    val q = app.query
    val info = (if (q.tree) "TREE // " else "") + "SORT " + q.sort.label + (if (q.descending) " ▼" else " ▲")
    panel("PROCESS TABLE // " + app.rows.size.toString() + " ENTITIES", *style, info = info) {
        row(h(24), gap(8), itemsCenter) {
            val f = q.filter
            box(grow, h(22), border(if (app.filtering) Accent else Grid), px(6), onClick = { app.startFilter() }) {
                text(
                    if (f.isEmpty() && !app.filtering) "[/] FILTER: NAME, USER, COMMAND OR PID" else "FILTER // " + f + (if (app.filtering) "_" else ""),
                    textSm, fg(if (f.isEmpty() && !app.filtering) Muted else Accent),
                )
            }
            if (f.isNotEmpty()) button("CLEAR", onClick = { app.setFilter("") })
            button(if (q.tree) "[T] LIST" else "[T] TREE", onClick = { app.toggleTree() })
        }
        row(h(18), gap(4), px(4)) {
            headerCell(app, "PID", SortKey.PID, w(64), textRight)
            headerCell(app, "NAME", SortKey.NAME, grow)
            headerCell(app, "USER", SortKey.USER, w(84))
            headerCell(app, "CPU%", SortKey.CPU, w(104), textRight)
            headerCell(app, "MEM", SortKey.MEM, w(76), textRight)
            headerCell(app, "THR", SortKey.THREADS, w(44), textRight)
            headerCell(app, "ST", SortKey.STATE, w(26), textCenter)
        }
        rule()
        list(
            app.rows, 18, app.scroll, grow,
            onWheel = { dy -> app.scrollBy(wheelRows(dy)) },
            onVisible = { n -> app.onTableRows(n) },
        ) { r, _ -> procRow(app, r) }
    }
}

/** Wheel delta to rows: three rows per notch, at least one row for a small (touchpad) delta. */
fun wheelRows(dy: Float): Int {
    val n = (dy * 3f).toInt()
    if (n == 0) return if (dy > 0f) 1 else if (dy < 0f) -1 else 0
    return n
}

fun Ui.headerCell(app: App, label: String, key: SortKey, vararg style: Style) {
    val active = app.query.sort == key
    val arrow = if (!active) "" else if (app.query.descending) " ▼" else " ▲"
    text(
        label + arrow, *style, textSm, bold, fg(if (active) Accent else Frame), hover(fg(Text)),
        onClick = { app.sortBy(key) },
        tooltip = { listOf("SORT BY " + label, if (active) "CLICK AGAIN TO REVERSE" else "CLICK TO SORT") },
    )
}

fun Ui.procRow(app: App, r: ProcRow) {
    val p = r.proc
    val selected = p.pid == app.selectedPid
    val cpuShare = p.cpu / 100.0
    val indent = if (r.depth == 0) "" else "  ".repeat(minOf(r.depth, 12) - 1) + "└ "
    row(
        h(18), gap(4), px(4), hover(bg(Frame, 0.16)), cond(selected, bg(Accent, 0.24)),
        onClick = { app.openProcess(p.pid) },
    ) {
        text(p.pid.toString(), w(64), textSm, textRight, fg(Muted))
        text(indent + p.name, grow, textSm, fg(Text))
        text(p.user, w(84), textSm, fg(if (app.isOwn(p)) Ok else Muted))
        tiltedMeter(minOf(1.0, cpuShare), levelRole(cpuShare, 0.5, 0.8), w(46), h(9))
        text(fixed(p.cpu, 1), w(54), textSm, textRight, fg(levelRole(cpuShare, 0.5, 0.8)))
        text(formatBytes(p.rss), w(76), textSm, textRight, fg(Text))
        text(p.threads.toString(), w(44), textSm, textRight, fg(Muted))
        text(p.state, w(26), textSm, textCenter, fg(stateRole(p.state)))
    }
}

fun stateRole(s: String): Role = when (s) {
    "R" -> Ok
    "D" -> Warn
    "Z", "X" -> Danger
    "T", "t" -> Info
    else -> Muted
}

/** The control column of the minimal preset (the right-hand panel of the hex-core reference). */
fun Ui.reactorControl(app: App, vararg style: Style) {
    val cpu = app.cpuShown
    panel("REACTOR CORE // CONTROL", *style) {
        readout("SYNC RATE", pct1(cpu), role = levelRole(cpu), big = true)
        readout("PATTERN", patternFor(cpu), role = levelRole(cpu))
        button("[1] FULL HUD", onClick = { app.setLayout(LayoutPreset.FULL) })
        button("[2] PROCESS FOCUS", onClick = { app.setLayout(LayoutPreset.PROCESS) })
        button("[C] CYCLE COLOR SCHEME", onClick = { app.cycleTheme() })
        button("[F2] CONFIGURATION", role = Accent, onClick = { app.open(SettingsOverlay) })
        rule()
        grid(gridCols(2), gap(8)) {
            readout("MEMORY", pct1(app.memShown), role = levelRole(app.memShown))
            readout("SWAP", pct1(app.swapShown), role = levelRole(app.swapShown))
            readout("DOWNLINK", formatRate(app.snap.netDown))
            readout("UPLINK", formatRate(app.snap.netUp), role = Info)
            readout("UPTIME", formatUptime(app.snap.uptime), role = Accent)
            readout("LOAD 1M", fixed(app.snap.load1, 2))
        }
        spacer(grow)
        coreTiles(app.coresShown, minCell = 58)
        warningBlock(app.cpuAlert, blinkOn(app), h(64))
    }
}

/** The busiest interface by traffic, plus how many others there are: `ETH0 +3`. */
fun interfaceSummary(net: List<NetIface>): String {
    if (net.isEmpty()) return "NO LINK"
    var best = net[0]
    for (n in net) if (n.up + n.down > best.up + best.down) best = n
    return if (net.size == 1) best.name.uppercase() else best.name.uppercase() + " +" + (net.size - 1).toString()
}
