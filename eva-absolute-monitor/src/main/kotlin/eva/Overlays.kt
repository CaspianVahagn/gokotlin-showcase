package eva

import eva.hud.*
import eva.settings.LayoutPreset
import eva.settings.PanelId
import eva.settings.REFRESH_STEPS
import eva.sys.fixed
import eva.sys.formatBytes
import eva.sys.stateName
import eva.theme.Palette
import eva.theme.Role.*
import eva.theme.Themes
import eva.theme.levelRole
import go.time.unixMilli

/** The modal layer of the model, if any. */
fun Ui.overlays(app: App) {
    when (val o = app.overlay) {
        null -> {}
        is ProcessDetail -> processOverlay(app, o.pid)
        is KillConfirm -> killOverlay(app, o)
        is Notice -> noticeOverlay(app, o)
        is CoreDetail -> coreOverlay(app, o.core)
        SettingsOverlay -> settingsOverlay(app)
        HelpOverlay -> helpOverlay(app)
    }
}

fun Ui.processOverlay(app: App, pid: Int) {
    val p = app.procByPid(pid)
    overlay(w(720), h(430), onDismiss = { app.close() }) {
        if (p == null) {
            panel("ENTITY // " + pid.toString() + " // SIGNAL LOST", grow, bg(Surface, 0.97)) {
                text("THE PROCESS HAS EXITED.", textLg, fg(Danger), bold)
                spacer(grow)
                row(justifyEnd) { button("[ESC] CLOSE", w(140), onClick = { app.close() }) }
            }
            return@overlay
        }
        val own = app.isOwn(p)
        panel("ENTITY // " + p.pid.toString() + " // " + p.name.uppercase(), grow, bg(Surface, 0.97), info = stateName(p.state)) {
            grid(gridCols(4), gap(10)) {
                readout("USER", p.user, role = if (own) Ok else Muted)
                readout("STATE", stateName(p.state), role = stateRole(p.state))
                readout("PARENT PID", p.ppid.toString(), role = Text)
                readout("THREADS", p.threads.toString(), role = Text)
                readout("CPU", fixed(p.cpu, 1) + "%", role = levelRole(p.cpu / 100.0, 0.5, 0.8))
                readout("RESIDENT", formatBytes(p.rss))
                readout("VIRTUAL", formatBytes(p.vms), role = Text)
                readout("STARTED", startedText(p.started), role = Accent)
            }
            rule()
            text("» COMMAND LINE", textXs, fg(Muted))
            col(gap(2), grow, bg(Background, 0.6), p(8)) {
                // The text box of the 720 px overlay is about 680 px wide inside its padding.
                val lines = wrapText(if (p.cmdline.isEmpty()) "[" + p.name + "] (kernel thread or no access)" else p.cmdline, 670f, 10.5f)
                for (line in lines.take(8)) text(line, textSm, fg(Ok))
                if (lines.size > 8) text("… " + (lines.size - 8).toString() + " MORE LINES", textXs, fg(Muted))
            }
            row(gap(10), itemsCenter, h(28)) {
                if (own) {
                    text("OWNED BY YOU // SIGTERM AVAILABLE", grow, textXs, fg(Muted))
                } else {
                    text("NOT YOUR PROCESS // TERMINATION LOCKED", grow, textXs, fg(Danger))
                }
                button("COPY CMDLINE", w(130), onClick = { Clipboard.copy(if (p.cmdline.isEmpty()) p.name else p.cmdline) })
                button("[DEL] SIGTERM", w(150), role = Danger, enabled = own, onClick = { app.requestKill(p.pid) })
                button("[ESC] CLOSE", w(130), onClick = { app.close() })
            }
        }
    }
}

fun startedText(ms: Long): String = if (ms <= 0L) "?" else unixMilli(ms).format("2006-01-02 15:04")


fun Ui.killOverlay(app: App, o: KillConfirm) {
    val final = o.step == 2
    overlay(w(600), h(270), onDismiss = { app.close() }) {
        panel(
            if (final) "TERMINATION // FINAL CONFIRMATION" else "TERMINATION // STEP 1 OF 2",
            grow, bg(Surface, 0.97), border(Danger),
            info = "SIGTERM",
        ) {
            row(grow, gap(14)) {
                warningBlock(final, blinkOn(app), w(130), detail = if (final) "ARMED" else "STANDBY")
                col(grow, gap(6)) {
                    text(if (final) "SIGTERM WILL BE SENT TO" else "REQUEST TO TERMINATE", textSm, fg(Muted))
                    text(o.pid.toString() + " // " + o.name.uppercase(), textXl, fg(Danger), bold)
                    text("SIGTERM ONLY // NO SIGKILL // OWN PROCESSES ONLY", textXs, fg(Muted))
                    text(
                        if (final) "THE PROCESS MAY SAVE AND EXIT, OR IGNORE THE SIGNAL." else "PROCEED TO ARM THE SIGNAL. NOTHING IS SENT YET.",
                        textXs, fg(Text),
                    )
                }
            }
            row(gap(10), justifyEnd, h(28)) {
                button(
                    if (final) "[ENTER] ENGAGE SIGTERM" else "[ENTER] PROCEED",
                    w(220), role = Danger, onClick = { app.confirmKill() },
                )
                button("[ESC] ABORT", w(140), onClick = { app.close() })
            }
        }
    }
}

fun Ui.noticeOverlay(app: App, o: Notice) {
    overlay(w(560), h(190), onDismiss = { app.close() }) {
        panel(o.title, grow, bg(Surface, 0.97), border(if (o.ok) Ok else Danger)) {
            for (l in o.lines) text(l, textBase, fg(if (o.ok) Ok else Danger), bold)
            spacer(grow)
            row(justifyEnd, h(28)) { button("[ENTER] ACKNOWLEDGE", w(200), onClick = { app.close() }) }
        }
    }
}

fun Ui.coreOverlay(app: App, core: Int) {
    val hist = app.coreHist
    overlay(w(640), h(300), onDismiss = { app.close() }) {
        panel("REACTOR CORE // CELL " + idx2(core), grow, bg(Surface, 0.97), info = "LAST " + eva.HISTORY.toString() + " SAMPLES") {
            if (core < hist.size) {
                val now = if (core < app.coresShown.size) app.coresShown[core] else 0.0
                row(gap(14), h(40)) {
                    readout("LOAD", pct1(now), w(120), role = levelRole(now), big = true)
                    readout("PEAK", pct1(hist[core].max()), w(120), role = levelRole(hist[core].max()))
                    readout("STATE", patternFor(now), grow, role = levelRole(now))
                }
                graph(listOf(Series("CORE " + idx2(core), hist[core], levelRole(hist[core].max()))), grow, max = 1.0, format = { pct0(it) })
            }
            row(justifyEnd, h(28)) { button("[ESC] CLOSE", w(130), onClick = { app.close() }) }
        }
    }
}

fun Ui.helpOverlay(app: App) {
    overlay(w(760), h(410), onDismiss = { app.close() }) {
        panel("MANUAL // CONTROLS", grow, bg(Surface, 0.97)) {
            grid(gridCols(2), gap(4)) {
                for (k in KEYS) {
                    row(h(18), gap(8)) {
                        text(k.first, w(150), textSm, fg(Accent), bold)
                        text(k.second, grow, textSm, fg(Text))
                    }
                }
            }
            spacer(grow)
            row(justifyEnd, h(28)) { button("[ESC] CLOSE", w(130), onClick = { app.close() }) }
        }
    }
}

val KEYS: List<Pair<String, String>> = listOf(
    "F1 / ?" to "THIS MANUAL",
    "F2 / S" to "CONFIGURATION",
    "1 2 3" to "LAYOUT PRESET",
    "C" to "CYCLE COLOR SCHEME",
    "+ / -" to "REFRESH RATE",
    "/" to "FILTER PROCESSES",
    "T" to "TREE / LIST",
    "UP / DOWN" to "SELECT PROCESS",
    "PGUP / PGDN" to "PAGE",
    "ENTER" to "PROCESS DETAIL",
    "DEL / K" to "SIGTERM (2 STEPS)",
    "ESC" to "CLOSE / CLEAR FILTER",
    "Q" to "EMERGENCY_EXIT",
    "A / F3" to "ABSOLUTE SCAN (DISK)",
    "BKSP / R-CLICK" to "SCAN: LEVEL UP",
    "O / F / R" to "SCAN: SORT, FINDINGS, RESCAN",
    "CTRL+C" to "COPY TEXT UNDER POINTER",
    "CLICK HEADER" to "SORT / REVERSE",
    "CLICK ROW" to "PROCESS DETAIL",
    "CLICK CORE" to "CORE HISTORY",
    "WHEEL" to "SCROLL TABLE",
    "DRAG DIVIDER" to "RESIZE SPLIT",
    "HOVER" to "VALUE TOOLTIP",
)

fun Ui.settingsOverlay(app: App) {
    val s = app.settings
    val pn = s.panelsOrDefault
    overlay(w(820), h(420), onDismiss = { app.close() }) {
        panel("CONFIGURATION // HUD SETTINGS", grow, bg(Surface, 0.97), info = if (app.settingsPath == null) "NOT PERSISTED" else "AUTO-SAVED") {
            text("» COLOR SCHEME", textXs, fg(Muted))
            row(gap(10), h(54)) {
                for (t in Themes.all) {
                    val on = t.name == s.theme
                    col(
                        grow, chamfer(8), border(if (on) Accent else Frame), p(6), gap(4), cond(on, bg(Frame, 0.25)), hover(bg(Frame, 0.15)),
                        onClick = { app.setTheme(t.name) },
                    ) {
                        text((if (on) "■ " else "□ ") + t.label, textSm, fg(if (on) Accent else Text), bold)
                        swatch(t, h(14))
                    }
                }
            }
            text("» REFRESH RATE", textXs, fg(Muted))
            row(gap(8), h(26)) {
                for (ms in REFRESH_STEPS) {
                    val on = ms == s.refreshMs
                    button(ms.toString() + " MS", grow, cond(on, bg(Accent, 0.3)), role = if (on) Accent else Frame, onClick = { app.setRefresh(ms) })
                }
            }
            text("» LAYOUT PRESET", textXs, fg(Muted))
            row(gap(8), h(26)) {
                for (p in LayoutPreset.values()) {
                    val on = p == s.preset
                    button(
                        "[" + (p.ordinal + 1).toString() + "] " + p.label, grow, cond(on, bg(Accent, 0.3)),
                        role = if (on) Accent else Frame, onClick = { app.setLayout(p) },
                    )
                }
            }
            text("» VISIBLE PANELS", textXs, fg(Muted))
            grid(gridCols(3), gap(8)) {
                for (id in PanelId.values()) {
                    val on = pn.isOn(id)
                    button(
                        (if (on) "[■] " else "[□] ") + id.label, h(26), cond(on, bg(Ok, 0.15)),
                        role = if (on) Ok else Muted, onClick = { app.togglePanel(id) },
                    )
                }
            }
            spacer(grow)
            row(gap(10), itemsCenter, h(28)) {
                text(app.settingsPath ?: "SCREENSHOT MODE: SETTINGS ARE NOT WRITTEN", grow, textXs, fg(Muted))
                button("[ESC] CLOSE", w(130), onClick = { app.close() })
            }
        }
    }
}

/** The palette's roles as small swatches. */
fun Ui.swatch(t: Palette, vararg style: Style) {
    canvas(*style) {
        val cs = listOf(t.frame, t.accent, t.ok, t.warn, t.danger, t.info, t.text, t.muted)
        val w = area.w / cs.size
        for (i in cs.indices) {
            p.fillPolygon(parallelogramPoints(Area(area.x + i * w, area.y, w - 3f, area.h), area.h * 0.6f), cs[i])
        }
    }
}
