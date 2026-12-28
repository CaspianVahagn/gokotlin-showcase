package eva

import eva.hud.*
import eva.scan.BoardEntry
import eva.scan.BoardPlan
import eva.scan.ChipKind
import eva.scan.ScanNode
import eva.scan.ScanProgress
import eva.scan.ScanSort
import eva.scan.ScanState
import eva.scan.boardColor
import eva.scan.chipName
import eva.scan.drawBoardBase
import eva.scan.drawChip
import eva.scan.drawCpu
import eva.scan.drawCpuLines
import eva.scan.drawHighlight
import eva.scan.drawTrace
import eva.scan.drawTraces
import eva.scan.largestProjectOffender
import eva.scan.reclaimable
import eva.scan.traceColor
import eva.sys.fixed
import eva.sys.formatBytes
import eva.theme.Palette
import eva.theme.Role.*
import go.time.unix as unixTime

/*
 * The Absolute Scan view: an ncdu-like disk usage explorer drawn as a circuit board. The board is
 * on the left (one chip per subdirectory, area by size), the manifest on the right (summary, the
 * sortable list that mirrors the chips, the inspector with the suggested cleanup command). The tool
 * only reads the disk: commands are shown and copied, never run.
 */

fun Ui.scanScreen(app: App) {
    val s = app.scan
    s.beginFrame()
    row(grow, gap(10)) {
        scanBoardPanel(app, grow)
        scanSidePanel(app, w(if (wide(1300)) 420 else 340))
    }
}

private fun Ui.scanBoardPanel(app: App, vararg style: Style) {
    val s = app.scan
    val j = s.job
    val level = s.level
    val title = if (level != null) "ABSOLUTE SCAN // " + s.displayPath(level) else "ABSOLUTE SCAN // " + (if (j == null) "IDLE" else if (j.isHome) "~" else j.rootPath)
    val info = if (level != null) "RECLAIMABLE CANDIDATES " + formatBytes(s.reclaimableTotal()) else ""
    panel(title, *style, info = info) {
        row(h(26), gap(8), itemsCenter) {
            button("[BKSP] UP", w(110), enabled = level?.parent != null, onClick = { s.up() })
            breadcrumb(app)
            spacer(grow)
            if (s.nixStoreExists && !s.showingHome) button("[~] HOME SCAN", onClick = { s.showHome() })
            button("[R] RESCAN", onClick = { s.rescan() })
            button("[A] MONITOR", role = Accent, onClick = { app.closeScan() })
        }
        if (level == null) loadingBoard(app)
        else if (s.replay >= 0.0) replayBoard(app, level)
        else finishedBoard(app, level)
    }
}

private fun Ui.breadcrumb(app: App) {
    val s = app.scan
    val level = s.level ?: return
    val trail = level.trail()
    // Long trails keep the root and the last levels.
    val from = if (trail.size > 6) trail.size - 5 else 0
    row(gap(4), itemsCenter) {
        for (i in trail.indices) {
            if (i > 0 && i < from) continue
            val n = trail[i]
            val last = i == trail.size - 1
            if (i > 0) text(if (i == from && from > 1) "/ … /" else "/", textSm, fg(Muted))
            val label = if (i == 0) (if (s.job?.isHome == true) "~" else n.name) else n.name
            text(label, textSm, bold, fg(if (last) Accent else Frame), hover(fg(Text)), onClick = { s.goTo(n) })
        }
    }
}

private fun Ui.finishedBoard(app: App, level: ScanNode) {
    val s = app.scan
    canvas(grow) {
        val a = area
        val c = colors
        val plan = s.boardPlan(a)
        val reclaimHere = reclaimable(level)
        val build = finishedPicture(app, level, plan, c)
        p.layer(boardKey(app, "scan", a, c), a, build)
        val hot = s.highlightChip(plan)
        if (hot >= 0) drawHighlight(p, plan, hot, c)
        zone(plan.cpu, tooltip = {
            listOf(s.pathOf(level), "TOTAL " + formatBytes(level.bytes) + " // " + groupDigits(level.items) + " ITEMS", "RECLAIMABLE HERE " + formatBytes(reclaimHere), "UNREADABLE " + groupDigits(level.unreadable))
        })
        for (i in plan.chips.indices) {
            val ch = plan.chips[i]
            val e = ch.entry
            val node = e.node
            zone(
                ch.body,
                onClick = if (e.kind == ChipKind.DIR && node != null) { -> s.enter(node) } else null,
                tooltip = { entryTooltip(app, e, ch.share, level) },
            )
        }
    }
}

private fun boardKey(app: App, kind: String, a: Area, c: Palette): String =
    kind + "|" + app.scan.generation.toString() + "|" + (app.scan.level?.relPath() ?: "") + "|" + a.toString() + "|" + c.name

/** The board of [level] without its packages: the substrate and the CPU with the level's totals. */
private fun drawBase(lp: Painter, app: App, level: ScanNode, plan: BoardPlan, c: Palette, reclaimHere: Long) {
    val s = app.scan
    drawBoardBase(lp, plan, c, "EVA-SCAN REV.A // " + s.displayPath(level), "AREA PROPORTIONAL TO APPARENT SIZE // READ-ONLY")
    val lines = listOf(
        formatBytes(level.bytes),
        groupDigits(level.items) + " ITEMS",
        level.children.size.toString() + " DIRS // " + level.files.toString() + " FILES",
        "RECLAIM " + formatBytes(reclaimHere),
    )
    drawCpu(lp, plan, c, if (level.parent == null) s.displayPath(level) else level.name, lines)
}

/** Everything static of the finished board, as one picture. */
private fun finishedPicture(app: App, level: ScanNode, plan: BoardPlan, c: Palette): (Painter) -> Unit {
    val reclaimHere = reclaimable(level)
    return { lp ->
        drawBase(lp, app, level, plan, c, reclaimHere)
        drawTraces(lp, plan, c)
        for (ch in plan.chips) drawChip(lp, ch, c)
    }
}

/** Seconds the sweeping line takes down the board; a package below it takes [CHIP_PAINT_SECONDS] more. */
private const val SWEEP_SECONDS = 1.7
private const val CHIP_PAINT_SECONDS = 0.75

/** When the eased line, which starts at the top of [plan]'s board, passes [y]: seconds into the replay. */
fun sweepReaches(plan: BoardPlan, y: Float): Double {
    val share = clampD(((y - plan.area.y) / maxF(1f, plan.area.h)).toDouble(), 0.0, 1.0)
    return SWEEP_SECONDS * kotlin.math.acos(1.0 - 2.0 * share) / kotlin.math.PI
}

/**
 * The replay after a scan: the final board, painted from the top as a line sweeps over it. Each package the
 * line reaches grows its trace to the bus, fills and prints its label. A click shows the board at once.
 */
private fun Ui.replayBoard(app: App, level: ScanNode) {
    val s = app.scan
    canvas(grow, onClick = { s.endReplay() }) {
        val a = area
        val c = colors
        val plan = s.boardPlan(a)
        val t = s.replay
        // The finished picture is drawn now, not in the frame that shows it first.
        p.prepare(boardKey(app, "scan", a, c), a, finishedPicture(app, level, plan, c))
        val reclaimHere = reclaimable(level)
        p.layer(boardKey(app, "replay", a, c), a) { lp -> drawBase(lp, app, level, plan, c, reclaimHere) }
        for (i in plan.chips.indices) {
            val ch = plan.chips[i]
            val age = t - sweepReaches(plan, ch.body.y)
            if (age <= 0.0) continue
            val tr = plan.traceOf(i)
            val upTo = clampD(age / 0.45, 0.0, 1.0).toFloat()
            if (tr != null) drawTrace(p, tr, if (upTo < 1f) c.ok else traceColor(ch.entry, c), c.background, upTo)
        }
        for (ch in plan.chips) {
            val age = t - sweepReaches(plan, ch.body.y)
            if (age > 0.35) drawChip(p, ch, c, clampD((age - 0.35) / (CHIP_PAINT_SECONDS - 0.35), 0.0, 1.0).toFloat())
        }
        if (t < SWEEP_SECONDS) drawScanLine(p, plan.area, t / SWEEP_SECONDS, c)
    }
}

/** Seconds the scan line takes from one edge of the board to the other. */
private const val SCAN_LINE_SECONDS = 3.5

/**
 * The scan line at [phase] (0..1 is downwards, 1..2 upwards, then again): eased at the turning points, with a
 * glow trail behind it that is as long as it is fast.
 */
private fun drawScanLine(p: Painter, board: Area, phase: Double, c: Palette) {
    val turn = phase % 2.0
    val down = turn < 1.0
    val u = if (down) turn else 2.0 - turn
    val eased = (1.0 - kotlin.math.cos(kotlin.math.PI * u)) / 2.0
    val speed = kotlin.math.sin(kotlin.math.PI * u).toFloat()
    val inner = board.inset(8f)
    val y = inner.y + ((inner.h - 2f) * eased).toFloat()
    val behind = if (down) -1f else 1f
    for (k in 1..10) {
        val gy = y + behind * k.toFloat() * 5f * speed
        if (gy < inner.y || gy + 5f > inner.bottom) continue
        p.fillRect(Area(inner.x, gy, inner.w, maxF(1f, 5f * speed)), c.ok.alpha(0.13 * (1.0 - k.toDouble() / 11.0)))
    }
    p.fillRect(Area(inner.x, y - 2f, inner.w, 6f), c.ok.alpha(0.18))
    p.fillRect(Area(inner.x, y, inner.w, 2f), c.ok.alpha(0.95))
}

/**
 * The board while the walk runs: empty, with the CPU counting and a line that moves up and down. Nothing on it
 * depends on how far the walk is, so it moves alike however long a directory takes.
 */
private fun Ui.loadingBoard(app: App) {
    val s = app.scan
    val j = s.job
    if (j == null) {
        text("NO SCAN", textLg, fg(Muted))
        return
    }
    val pr = j.progress()
    canvas(grow) {
        val a = area
        val c = colors
        val plan = s.emptyPlan(a)
        val head = if (pr.state == ScanState.FAILED) "SCAN FAILED" else if (pr.state == ScanState.CANCELLED) "CANCELLED" else "SCANNING"
        val name = if (j.isHome) "~" else j.rootPath
        p.layer(boardKey(app, "scanning|" + head, a, c), a) { lp ->
            drawBoardBase(lp, plan, c, "EVA-SCAN REV.A // " + name + " // " + head, "THE BOARD IS PAINTED WHEN THE SCAN IS DONE")
            drawCpu(lp, plan, c, name, emptyList())
        }
        val blink = ((time * 2.0).toInt() % 2) == 0
        drawCpuLines(p, plan, c, listOf(head + (if (blink) " _" else ""), formatBytes(pr.bytes), groupDigits(pr.dirs) + " DIRS", groupDigits(pr.files) + " FILES", fixed(pr.seconds, 1) + " S"))
        if (pr.state == ScanState.RUNNING || pr.state == ScanState.DONE) drawScanLine(p, plan.area, s.scanSeconds / SCAN_LINE_SECONDS, c)
        progressReadout(this, pr, plan)
    }
}

/** The progress strip at the bottom of the loading board: dirs/s, bytes counted, the current path. */
private fun progressReadout(d: Draw, pr: ScanProgress, plan: BoardPlan) {
    val c = d.colors
    val a = Area(plan.field.x, plan.area.bottom - 74f, plan.field.w, 40f)
    d.p.fillRect(a, c.background.alpha(0.92))
    d.p.strokeRect(a.inset(0.5f), c.ok.alpha(0.7), 1f)
    val rate = if (pr.seconds > 0.0) (pr.dirs / pr.seconds).toLong() else 0L
    val line1 = groupDigits(pr.dirs) + " DIRS // " + groupDigits(rate) + " DIRS/S // " + formatBytes(pr.bytes) + " COUNTED // " +
        groupDigits(pr.files) + " FILES // " + fixed(pr.seconds, 1) + " S" + (if (pr.unreadable > 0L) " // " + groupDigits(pr.unreadable) + " UNREADABLE" else "")
    d.p.text(fitText(line1, a.w - 16f, 10.5f, true), Area(a.x + 8f, a.y + 4f, a.w - 16f, 15f), 10.5f, c.ok, TextAlign.LEFT, true)
    val cur = if (pr.message.isNotEmpty()) pr.message else "▶ " + pr.current
    d.p.text(fitText(cur, a.w - 16f, 9.5f), Area(a.x + 8f, a.y + 21f, a.w - 16f, 14f), 9.5f, if (pr.message.isNotEmpty()) c.danger else c.muted, TextAlign.LEFT, false)
    d.copyable(a, cur)
    // An indeterminate bar: stripes running along the top edge.
    val off = ((d.time * 60.0).toInt() % 24).toFloat()
    var x = a.x - 24f + off
    while (x < a.right) {
        val x0 = maxF(a.x, x)
        val x1 = minF(a.right, x + 12f)
        if (x1 > x0) d.p.fillRect(Area(x0, a.y - 3f, x1 - x0, 2f), c.ok)
        x += 24f
    }
}

/** The tooltip of a chip or row: path, size, items, category, hint, last modified, the suggested command. */
fun entryTooltip(app: App, e: BoardEntry, share: Double, level: ScanNode?): List<String> {
    val s = app.scan
    val node = e.node
    val lines = mutableListOf<String>()
    when (e.kind) {
        ChipKind.MISC -> {
            lines.add("MISC // " + e.count.toString() + " SMALL ENTRIES")
            lines.add("SIZE " + formatBytes(e.bytes) + " (" + fixed(share * 100.0, 1) + "%)")
            lines.add("TOO SMALL FOR A PACKAGE: SEE THE LIST")
            return lines
        }
        ChipKind.FILES -> {
            lines.add((if (level != null) s.pathOf(level) else "") + " // FILES")
            lines.add(e.count.toString() + " FILES DIRECTLY IN THIS DIRECTORY")
            lines.add("SIZE " + formatBytes(e.bytes) + " (" + fixed(share * 100.0, 1) + "%)")
            return lines
        }
        ChipKind.DIR -> {}
    }
    if (node == null) return listOf(e.name, formatBytes(e.bytes))
    lines.add(s.pathOf(node))
    lines.add("SIZE " + formatBytes(node.bytes) + (if (share > 0.0) " (" + fixed(share * 100.0, 1) + "%)" else "") + " // " + groupDigits(node.items) + " ITEMS")
    lines.add("LAST MODIFIED " + lastModified(node))
    val r = node.rule
    if (r != null) {
        lines.add("CATEGORY " + r.tag)
        lines.add(r.hint)
    }
    if (node.stale) {
        lines.add("STALE PROJECT // NO FILE CHANGED FOR " + node.staleDays.toString() + " DAYS")
        val big = largestProjectOffender(node)
        if (big != null) lines.add("HOLDS " + big.name + " // " + formatBytes(big.bytes))
    }
    if (node.inOffender) lines.add("PART OF AN OFFENDER ABOVE (COUNTED THERE)")
    val cmd = suggestedCommand(app, node)
    if (cmd != null) lines.add("SUGGESTED (NOT RUN): " + cmd)
    if (node.unreadable > 0L) lines.add(groupDigits(node.unreadable) + " ENTRIES UNREADABLE")
    lines.add(if (node.children.isEmpty()) "CTRL+C COPIES THIS" else "CLICK: OPEN // CTRL+C: COPY THIS")
    return lines
}

/** The cleanup command suggested for [node] (its own rule, or a stale project's largest offender); null for a clean directory. */
fun suggestedCommand(app: App, node: ScanNode): String? {
    val s = app.scan
    val r = node.rule
    if (r != null) return r.commandFor(s.pathOf(node))
    if (node.stale) {
        val big = largestProjectOffender(node) ?: return null
        return big.rule?.commandFor(s.pathOf(big))
    }
    return null
}

/** `2026-11-30` from the newest file time, or a dash. */
fun lastModified(n: ScanNode): String = if (n.newest <= 0L) "—" else unixTime(n.newest, 0L).format("2006-01-02")

/** 1234567 as `1,234,567`. */
fun groupDigits(v: Long): String {
    val s = (if (v < 0L) -v else v).toString()
    val sb = StringBuilder()
    if (v < 0L) sb.append('-')
    for (i in 0 until s.length) {
        if (i > 0 && (s.length - i) % 3 == 0) sb.append(',')
        sb.append(s[i])
    }
    return sb.toString()
}

// ---- side panel ------------------------------------------------------------------------------------

private fun Ui.scanSidePanel(app: App, vararg style: Style) {
    val s = app.scan
    val root = s.root
    val j = s.job
    panel("MANIFEST // " + (if (s.findingsTab) "FINDINGS" else "LEVEL"), *style, info = if (root != null) s.rows().size.toString() + " ENTRIES" else "") {
        if (root == null || j == null || s.level == null) {
            loadingManifest(app)
            return@panel
        }
        val pr = j.progress()
        grid(gridCols(2), gap(6)) {
            readout("SCANNED", formatBytes(root.bytes), role = Text)
            readout("ITEMS", groupDigits(root.items), role = Text)
            readout("RECLAIMABLE CANDIDATES", formatBytes(s.reclaimableTotal()), role = Warn)
            readout("STALE PROJECTS", s.staleCount().toString(), role = if (s.staleCount() > 0) Danger else Ok)
            readout("SCAN TIME", fixed(pr.seconds, 1) + " S", role = Accent)
            readout("UNREADABLE", groupDigits(root.unreadable), role = if (root.unreadable > 0L) Warn else Muted)
        }
        if (s.nixStoreExists && s.showingHome) {
            row(h(24), gap(6), itemsCenter, border(Grid), px(6)) {
                text("NIX STORE // " + NIX_STORE + " // OUTSIDE ~, NOT SCANNED", grow, textXs, fg(Info))
                button("SCAN IT", onClick = { s.startNixStore() })
            }
        }
        row(h(24), gap(6)) {
            button("LEVEL", grow, cond(!s.findingsTab, bg(Accent, 0.3)), role = if (!s.findingsTab) Accent else Frame, onClick = { s.showFindings(false) })
            button("[F] FINDINGS", grow, cond(s.findingsTab, bg(Accent, 0.3)), role = if (s.findingsTab) Accent else Frame, onClick = { s.showFindings(true) })
        }
        if (!s.findingsTab) {
            row(h(22), gap(6)) {
                for (o in ScanSort.values()) {
                    val on = o == s.sort
                    button(o.label, grow, cond(on, bg(Frame, 0.3)), role = if (on) Accent else Frame, onClick = { s.setSort(o) })
                }
            }
        }
        rule()
        val rows = s.rows()
        list(
            rows, 18, s.scroll, grow, minH(60),
            onWheel = { dy -> s.scrollBy(wheelRows(dy)) },
            onVisible = { n -> s.onRows(n) },
        ) { node, i -> scanRow(app, node, i) }
        inspector(app)
    }
}

private fun Ui.loadingManifest(app: App) {
    val s = app.scan
    val j = s.job ?: return
    val pr = j.progress()
    grid(gridCols(2), gap(6)) {
        readout("COUNTED", formatBytes(pr.bytes), role = Ok)
        readout("DIRECTORIES", groupDigits(pr.dirs), role = Text)
        readout("FILES", groupDigits(pr.files), role = Text)
        readout("ELAPSED", fixed(pr.seconds, 1) + " S", role = Accent)
    }
    text("» TOP LEVEL AS SCANNED", textXs, fg(Muted))
    val live = j.live().sortedWith(compareByDescending<eva.scan.LiveEntry> { it.bytes }.thenBy { it.name })
    col(gap(1), grow) {
        for (e in live.take(28)) {
            row(h(17), gap(6), px(4)) {
                text((if (e.done) "■ " else "□ ") + e.name, grow, textSm, fg(if (e.done) Text else Muted))
                if (e.rule != null) text("◆", w(12), textSm, fg(Warn))
                text(formatBytes(e.bytes), w(84), textSm, textRight, fg(if (e.done) Accent else Muted))
            }
        }
    }
    text("READ-ONLY // NOTHING ON DISK IS CHANGED", textXs, fg(Muted))
}

private fun Ui.scanRow(app: App, node: ScanNode, i: Int) {
    val s = app.scan
    val level = s.level
    val selected = i == s.selected
    val hot = s.hotRow === node
    val total = if (s.findingsTab) (s.root?.bytes ?: 1L) else (level?.bytes ?: 1L)
    val share = if (total <= 0L) 0.0 else node.bytes.toDouble() / total.toDouble()
    val r = node.rule
    val flag = if (node.stale) "STALE " + node.staleDays.toString() + "D" else r?.category?.label ?: ""
    val name = if (s.findingsTab) s.displayPath(node) else node.name + (if (node.children.isNotEmpty()) "/" else "")
    box(h(18), hover(bg(Frame, 0.16)), cond(selected || hot, bg(Accent, 0.22)), onClick = { s.open(node) }) {
        // Records the row's box for the pointer (the board highlights its chip).
        canvas { s.recordRow(area, node) }
        row(gap(4), px(4), itemsCenter) {
            text(name, grow, textSm, fg(if (node.stale) Danger else if (r != null) Warn else Text))
            if (flag.isNotEmpty()) text(flag, w(if (s.findingsTab) 92 else 110), textXs, fg(if (node.stale) Danger else Warn))
            tiltedMeter(minOf(1.0, share), if (r != null || node.stale) Warn else Ok, w(36), h(8))
            text(formatBytes(node.bytes), w(70), textSm, textRight, fg(Accent))
        }
    }
}

/** Pixels of a 9 px line that fit the inspector at the default split of a 1280 px window. */
private const val INSPECTOR_W = 300f

private const val INSPECTOR_HELP = "CLICK OPENS A DIRECTORY // BKSP OR RIGHT CLICK GOES UP // CTRL+C COPIES THE TOOLTIP OR THE TEXT UNDER THE POINTER"

/** The inspector: the entry last hovered or selected, with its hint and the suggested command (copy, never run). */
private fun Ui.inspector(app: App) {
    val s = app.scan
    val e = s.inspected
    col(gap(3), h(196), border(Grid), p(8), bg(Background, 0.7)) {
        text("» INSPECTOR // HOVER A CHIP OR A ROW", textXs, fg(Muted))
        val node = e?.node
        if (e == null || node == null) {
            if (e != null) text(chipName(e) + " // " + formatBytes(e.bytes), textSm, fg(Text), bold)
            for (l in wrapText(INSPECTOR_HELP, INSPECTOR_W, 9f)) text(l, textXs, fg(Muted))
            return@col
        }
        val path = s.pathOf(node)
        text(node.name, textBase, bold, fg(if (node.stale) Danger else if (node.rule != null) Warn else Accent))
        text(path, textXs, fg(Muted))
        text(formatBytes(node.bytes) + " // " + groupDigits(node.items) + " ITEMS // MODIFIED " + lastModified(node), textXs, fg(Text))
        val r = node.rule
        if (node.stale) text("STALE PROJECT // " + node.staleDays.toString() + " DAYS UNTOUCHED", textXs, bold, fg(Danger))
        if (r != null) text(r.tag, textXs, bold, fg(Warn))
        val hint = if (r != null) r.hint else if (node.stale) "Untouched project with a large regenerable folder inside." else "No known offender pattern."
        for (l in wrapText(hint, INSPECTOR_W, 9f).take(2)) text(l, textXs, fg(Text))
        spacer(grow)
        val cmd = suggestedCommand(app, node)
        if (cmd != null) {
            text("» SUGGESTED COMMAND // SHOWN, NEVER RUN BY THIS TOOL", textXs, fg(Muted))
            row(gap(6), h(24), itemsCenter) {
                box(grow, h(22), border(Warn), px(6), bg(Background)) { text(cmd, textSm, fg(Ok)) }
                button("COPY", w(64), role = Warn, onClick = { Clipboard.copy(cmd) })
            }
        }
        row(gap(6), h(24)) {
            button("COPY PATH", grow, onClick = { Clipboard.copy(path) })
            if (node.children.isNotEmpty() && node !== s.level) button("OPEN", w(80), onClick = { s.enter(node) })
        }
    }
}
