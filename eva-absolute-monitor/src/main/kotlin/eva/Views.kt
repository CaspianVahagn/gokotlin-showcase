package eva

import eva.hud.*
import eva.settings.LayoutPreset
import eva.sys.formatUptime
import eva.theme.Role.*

/*
 * The screens, as markup. `screen` is the whole window: a header, the body of the layout preset,
 * the key-hint footer, and the overlay on top. Visibility, presets and overlays are plain `if` /
 * `when` over the model.
 */

fun Ui.screen(app: App) {
    box {
        col(p(14), gap(10)) {
            header(app)
            if (app.mode == AppMode.SCAN) {
                scanScreen(app)
            } else {
                when (app.settings.preset) {
                    LayoutPreset.FULL -> fullHud(app)
                    LayoutPreset.PROCESS -> processFocus(app)
                    LayoutPreset.MINIMAL -> minimal(app)
                }
            }
            footer(app)
        }
        overlays(app)
    }
}

fun Ui.header(app: App) {
    val preset = app.settings.preset
    row(h(38), gap(10), itemsCenter) {
        canvas(w(34), h(34)) {
            p.hexagon(area.cx, area.cy, 15f, null, colors.accent, 1.5f, true)
            p.hexagon(area.cx, area.cy, 8f, colors.frame.alpha(0.9), null, 1f, true)
        }
        col(grow, gap(1)) {
            text(
                if (wide(1360)) "REACTOR CORE // SYSTEM ABSOLUTE MONITOR" else "REACTOR CORE",
                textXl,
                fg(Accent),
                bold
            )
            text(
                "TASK SURVEILLANCE UNIT // " + app.snap.hostname.uppercase() + " // KERNEL " + app.snap.kernel +
                        (if (app.demo) " // SIMULATION FEED" else " // LIVE FEED"),
                textXs, fg(Muted),
            )
        }
        counter(formatUptime(app.snap.uptime), "UPTIME", role = Accent)
        counter(eva.sys.fixed(app.snap.load1, 2), "LOAD 1M", role = Ok)
        spacer(w(6))
        val scanning = app.mode == AppMode.SCAN
        for (p in LayoutPreset.values()) {
            val key = (p.ordinal + 1).toString()
            button("[" + key + "] " + p.label, cond(p == preset && !scanning, bg(Frame, 0.35)), onClick = {
                app.closeScan()
                app.setLayout(p)
            })
        }
        button("[A] ABSOLUTE SCAN", cond(scanning, bg(Warn, 0.3)), role = Warn, onClick = { app.toggleScan() })
        button("[C] " + app.palette.name.uppercase(), onClick = { app.cycleTheme() })
        button("[F2] SETTINGS", role = Accent, onClick = { app.open(SettingsOverlay) })
    }
    rule()
}

fun Ui.footer(app: App) {
    row(h(16), gap(12), itemsCenter) {
        if (app.mode == AppMode.SCAN) {
            text("ABSOLUTE SCAN // READ-ONLY: COMMANDS ARE SHOWN, NEVER RUN", w(360), textXs, fg(Muted))
            text(
                "[CLICK] OPEN // [BKSP / RIGHT CLICK] UP // [O] SORT // [F] FINDINGS // [R] RESCAN // [CTRL+C] COPY // [A] MONITOR // [Q] EMERGENCY_EXIT",
                grow, textXs, textCenter, fg(Danger),
            )
            spacer(w(360))
            return@row
        }
        val left = when {
            app.lastError.isNotEmpty() -> app.lastError
            app.filtering -> "FILTER INPUT // " + app.query.filter + "_"
            app.sampleFault.isNotEmpty() -> app.sampleFault
            else -> "REFRESH " + app.settings.refreshMs.toString() + " MS // " + app.rows.size.toString() + " ENTITIES"
        }
        val failed = left == app.lastError || left == app.sampleFault
        text(left, w(360), textXs, fg(if (failed) Danger else Muted))
        text(
            "[F1] HELP // [F2] SETTINGS // [A] SCAN // [/] FILTER // [T] TREE // [C] THEME // [1-3] LAYOUT // [ENTER] DETAIL // [DEL] SIGTERM // [Q] EMERGENCY_EXIT",
            grow, textXs, textCenter, fg(Danger),
        )
        spacer(w(360))
    }
}

/** Preset "full HUD": CPU, memory and status on top; processes, network and storage below. Both splits drag. */
fun Ui.fullHud(app: App) {
    val pn = app.settings.panelsOrDefault
    split(
        app.split("full.v", 0.55), { app.setSplit("full.v", it) }, grow,
        horizontal = false, minFirst = 240, minSecond = 200,
        first = {
            if (pn.cpu || pn.memory || pn.status) {
                row(gap(10)) {
                    if (pn.cpu) cpuPanel(app, false, grow(5))
                    if (pn.memory) memoryPanel(app, false, grow(5))
                    // Narrow windows drop the status column: uptime and load are in the header too.
                    if (pn.status && wide(1150)) statusPanel(app, w(270))
                }
            }
        },
        second = {
            split(
                app.split("full.h", 0.64), { app.setSplit("full.h", it) },
                horizontal = true, minFirst = 420, minSecond = 300,
                first = { if (pn.processes) processPanel(app, grow) },
                second = {
                    if (pn.network || pn.disk) {
                        col(gap(10)) {
                            if (pn.network) networkPanel(app, grow)
                            if (pn.disk) storagePanel(app, grow)
                        }
                    }
                },
            )
        },
    )
}

/** Preset "process focus": the table takes most of the width; compact gauges beside it. */
fun Ui.processFocus(app: App) {
    val pn = app.settings.panelsOrDefault
    split(
        app.split("process.h", 0.68), { app.setSplit("process.h", it) }, grow,
        horizontal = true, minFirst = 520, minSecond = 300,
        first = { if (pn.processes) processPanel(app, grow) },
        second = {
            if (pn.cpu || pn.memory || pn.network || pn.status) {
                col(gap(10)) {
                    if (pn.cpu) cpuPanel(app, true, grow(3))
                    if (pn.memory) memoryPanel(app, true, grow(3))
                    if (pn.network) networkPanel(app, grow(2))
                    if (pn.status) statusStrip(app, h(86))
                }
            }
        },
    )
}

/** Preset "minimal": the reactor core alone, with a control column (the hex-core reference). */
fun Ui.minimal(app: App) {
    val pn = app.settings.panelsOrDefault
    row(grow, gap(14)) {
        if (pn.cpu) {
            box(grow) {
                hexCluster(app.coresShown, app.cpuShown, onCore = { i -> app.open(CoreDetail(i)) })
            }
        }
        reactorControl(app, w(400))
    }
}
