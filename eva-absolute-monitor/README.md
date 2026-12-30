# eva-absolute-monitor

A system monitor and disk usage explorer as a GPU desktop app, written in Kotlin® for gokt, a compiler that turns Kotlin® source code into Go and drawn with [gogpu/ui](https://github.com/gogpu/ui), in a wireframe HUD look. It shows CPU per core, memory, disks, network and a process table that can send SIGTERM after two confirmations, and a read-only map of what fills the home directory. It tries to show how a whole UI toolkit with a markup DSL looks in a few thousand lines of Kotlin®, and what Go comes out of it. It has no original program to compare with. All pictures show the built-in demo data.

![Full HUD](docs/screenshots/full-hud-default.png)

| | |
|---|---|
| ![Process focus, Kanagawa](docs/screenshots/process-focus-kanagawa.png) | ![Minimal](docs/screenshots/minimal-default.png) |
| ![Full HUD, Rose Pine](docs/screenshots/full-hud-rosepine.png) | ![Settings](docs/screenshots/overlay-settings.png) |
| ![Process detail](docs/screenshots/overlay-process-detail.png) | ![Kill confirmation](docs/screenshots/overlay-kill-step2.png) |
| ![Disk scan](docs/screenshots/scan-board.png) | ![One level down, Rose Pine](docs/screenshots/scan-drill-rosepine.png) |
| ![While scanning](docs/screenshots/scan-loading.png) | |

## Run and test

Needs Go 1.27, JDK 25 and the compiler `gokt`. The build is pure Go (`CGO_ENABLED=0`); the process table is Linux only.

```bash
CGO_ENABLED=0 gokt run                 # the real system
CGO_ENABLED=0 gokt run -- --demo       # simulated, deterministic data
CGO_ENABLED=0 gokt run -- --scan       # start in the disk scan
CGO_ENABLED=0 gokt test
```

All options, keys and the design: [docs/usage.md](docs/usage.md).

## Kotlin® and the Go it becomes

A panel of the view (shortened, `src/main/kotlin/eva/Panels.kt`):

```kotlin
panel("SYNC MATRIX // SYSTEM RAM ABSOLUTE MONITOR", *style, info = pct1(app.memShown)) {
    tiltedBars(memoryCells(app, if (compact) 32 else 60), grow, minH(60))
    grid(gridCols(autoFit(150)), gap(6)) {
        readout("IN USE", formatBytes(m.used), role = Danger)
        readout("AVAILABLE", formatBytes(m.available))
```

```go
hud.Ui_panel(u, "SYNC MATRIX // SYSTEM RAM ABSOLUTE MONITOR", style, hud.Pct1(app.MemShown), func(this *hud.Ui) {
	// ...
	hud.Ui_tiltedBars(this, MemoryCells(app, _t1), []hud.Style{hud.Grow, hud.MinH(60)}, 13)
	hud.Ui_grid(this, []hud.Style{hud.GridColsOf(hud.AutoFit(150)), hud.Gap(6)}, nil, nil, nil, func(_this1 *hud.Ui) {
		hud.Ui_readout(_this1, "IN USE", sys.FormatBytes(m.Used), []hud.Style{}, theme.RoleDanger, false)
		hud.Ui_readout(_this1, "AVAILABLE", sys.FormatBytes(m.Available), []hud.Style{}, theme.RoleOk, false)
```

Reading the settings file (`src/main/kotlin/eva/settings/Settings.kt`):

```kotlin
fun parseSettings(text: String): Settings = text.decodeJson(Settings()).normalized()
```

```go
func ParseSettings(text string) *Settings {
	_t1 := NewSettings("default", 1000, "full", NewPanels(true, true, true, true, true, true), map[string]float64{})
	rt.Check(json.Unmarshal([]byte(text), _t1))
	return Settings_normalized(_t1)
}
```

The Go is what the compiler writes into `gen/`; the `//line` comments that point back to the Kotlin® are left out here.

## Lines of code

Without blank lines and comments, counted by `scripts/loc.sh`:

| Part | Kotlin® | generated Go |
|---|---:|---:|
| app and views | 2092 | 3648 |
| HUD toolkit | 2287 | 3766 |
| disk scan | 1423 | 2284 |
| system data | 844 | 1873 |
| settings and theme | 254 | 635 |
| total | 6900 | 12206 |
| tests (135) | 1814 | |

The numbers of all projects are in the [overview](../README.md).

## Differences and limits

- The generated Go is longer than the Kotlin® and than Go written by hand: constructors, `String`, `Equals` and `HashCode` of the data classes, temporaries for `when` and `?:`, and every default argument filled in at the call.
- Each element with tokens builds a small slice, and each container takes a closure, on every frame. Go code by hand could avoid some of these allocations.
- The window needs a few hundred MB of resident memory, much of it for the graphics driver.
- The process table reads `/proc`, so other systems than Linux get no table data.
- The HUD font is Overpass Mono and the warning glyphs come from Source Han Mono, both under the SIL Open Font License; the licence texts are next to the files in `src/main/resources`.
