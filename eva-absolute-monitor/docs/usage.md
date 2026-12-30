# Usage and design

## Command line

Options:

```
--demo                 simulated, deterministic data instead of the real system
--theme NAME           default | rosepine | kanagawa (overrides the saved setting)
--layout NAME          full | process | minimal (overrides the saved setting)
--size WxH             window or screenshot size (default 1600x940)
--config PATH          settings file (default: ~/.config/eva-absolute-monitor/settings.json)
--scan                 open the Absolute Scan view (disk usage of ~, read-only) at start
--screenshot OUT.png   render one frame offscreen to OUT.png and exit (needs no display)
  --overlay NAME       process | kill | kill2 | settings | help | core | notice
  --hover X,Y          pointer position (hover state and tooltips)
  --click X,Y          click there first (repeatable)
  --scan-progress P    with --scan --demo: freeze the simulated scan at P (0..1) over its two phases:
                       below 0.5 the walk is at 2P, from 0.5 the board is painted to (P - 0.5) * 2, 1 is the board
```

With `--scan --screenshot` and without `--demo`, the real scan runs to the end before the frame is taken, and a summary line goes to stdout.

Screenshot mode renders on the CPU and never writes settings. With no display, `GOGPU_GRAPHICS_API=software` selects gogpu's software backend for the window.

Settings are saved to `~/.config/eva-absolute-monitor/settings.json`. While that file does not exist, the file the program wrote under its former name is read; it is left as it is.

## Keys and mouse

| Key | Action |
|---|---|
| `F1` / `?` | Help overlay |
| `F2` / `s` | Settings overlay |
| `1` `2` `3` | Layout preset: full HUD, process focus, minimal |
| `a` / `F3` | Absolute Scan view, and back to the monitor |
| `c` | Next colour scheme |
| `+` / `-` | Refresh rate (250, 500, 1000, 2000, 5000 ms) |
| `/` | Filter processes (name, user, command line, PID prefix); `Enter` keeps it, `Esc` clears it |
| `t` | Tree / list |
| `Up` / `Down`, `PgUp` / `PgDn`, `Home` / `End` | Select a process |
| `Enter` | Process detail |
| `Del` / `k` | SIGTERM the selected process (two steps: `Enter` twice, `Esc` aborts) |
| `Esc` | Close the overlay |
| `Ctrl+C` | Copy the tooltip, or the text under the pointer (any view or overlay) |
| `q` | Quit |

| Mouse | Action |
|---|---|
| Hover | Tooltip with the exact value (cores, memory cells, graphs, disks, table headers, splits) |
| Click a table header | Sort by it; click again to reverse |
| Click a process row | Process detail: command line, threads, memory, state, owner, and a SIGTERM button |
| Click a core hexagon | Core history |
| Wheel over the table | Scroll |
| Drag a divider | Resize the split (saved) |
| Click outside an overlay | Close it |
| `COPY` buttons | Copy a command line, path or suggested command (a "COPIED" toast confirms) |

Termination is deliberately narrow: SIGTERM only (never SIGKILL), only to processes whose real UID is yours (read again from `/proc/<pid>/status` just before the signal), never PID 1 or the monitor itself, and always after two confirmations. Demo mode never sends a signal.

## Absolute Scan

An ncdu-like view of what fills your home directory. Open it with the header button `[A] ABSOLUTE SCAN`, the key `a` or `F3`, or `--scan`.

**It is read-only.** It measures and shows; it never deletes, moves or changes anything on disk. For each flagged directory it shows a suggested command (for example `go clean -cache`, `npm cache clean --force`, `rm -rf -- '/home/you/app/node_modules'`). You can copy that command and run it yourself, but the tool never runs it.

The scan:
- walks `~`, hidden directories included, and sums apparent sizes (`st_size`);
- does not follow symlinks and stays on one filesystem (device id, like `ncdu -x`);
- counts hard links once;
- skips unreadable entries and counts them;
- runs off the UI thread, with up to 8 walker goroutines; leaving the view cancels a running scan.

Each directory's own entry counts too (4 KiB on ext4), as in ncdu, so the total is a little above `du -s --apparent-size -x`, which leaves directories out.

What it flags, from one table in `src/main/kotlin/eva/scan/Rules.kt`:
- **Home-level paths:**
  - tool and language caches: `~/.cache/go-build`, `~/go/pkg/mod`, `~/.gradle/caches`, `~/.m2/repository`, `~/.npm`, `~/.cargo/registry`, `~/.rustup`;
  - other data: `~/.local/share/Trash`, `~/.ollama`, `~/.cache/huggingface`, `~/.local/share/flatpak`, `~/.wine`, and others.
- **Project-local names:**
  - anywhere: `node_modules`, `.venv`, `__pycache__`, `.next`, `.godot`, and others;
  - only beside a project marker (`package.json`, `Cargo.toml`, `pom.xml`, `build.gradle(.kts)`, `settings.gradle(.kts)`, `go.mod`, `pyproject.toml`, `project.godot`): the ambiguous names `build`, `out`, `dist`, `target`, `vendor`.
- **Stale projects:** a project whose newest file is older than 14 days and that still holds an offender of at least 50 MiB. Files inside offenders do not count for the age, so a fresh `node_modules` does not make an old project look current.
- `/nix/store`, when it exists: an info row with a `SCAN IT` button. It is outside `~` and is never scanned unless you ask.

The board:
- shows one directory level;
- each entry is a chip whose area is proportional to its size, with pins and a label (designator, name, size, share);
- each chip has a routed trace to the data bus beside the CPU, which shows the level total;
- offenders are in the warning colour with a category tag; stale projects have a dashed outline and hazard stripes;
- small entries share one MISC package.

While the scan runs, the board is empty and a scan line moves up and down over it; the CPU and a readout count directories, directories per second, bytes, files and seconds and show the current path. The line shows for at least one second. When the walk is done the board is painted in 2.5 seconds: the line sweeps down once, and each package it reaches grows its trace to the bus, fills and prints its label. A click, `Esc` or a navigation key shows the board at once. Coming back to a finished scan does not paint it again.

| Key / mouse | Action |
|---|---|
| Hover a chip or row | Tooltip: path, size, items, category, hint, last modified, suggested command |
| Click a chip, `Enter` | Open that directory (the scanned data, no rescan) |
| `Backspace`, `Esc`, right click, mouse back, `[BKSP] UP` | Up one level (`Esc` at the top goes back to the monitor) |
| `Up` / `Down`, `PgUp` / `PgDn`, `Home` / `End` | Select in the side list |
| `o` | Sort the side list: size, name, offenders first |
| `f` | Findings tab: every offender and stale project, largest first |
| `r` | Rescan |
| `Ctrl+C`, `COPY` | Copy the tooltip, the text under the pointer, a path or the suggested command |
| `a` / `F3` / `1` `2` `3` | Back to the monitor |

A part of the system that cannot be read is left empty. When it fails in three samples in a row, the footer says which one and why (`SAMPLE FAILED // NETWORK: ...`) until a sample succeeds again.

## Architecture

```mermaid
flowchart LR
    S["sampler goroutine<br/>gopsutil, /proc, demo"] -->|Chan| M["App model<br/>(plain state, actions)"]
    D["DiskScan goroutines<br/>ReadDir + Lstat"] -->|mutex| T["ScanNode tree"] --> M
    M --> V["views<br/>Views.kt, Panels.kt,<br/>Overlays.kt, ScanView.kt"]
    V --> U["hud DSL<br/>Ui, Style tokens"]
    U --> L["layout<br/>pure function"]
    L --> R["Render.kt<br/>draw + hit zones"]
    R --> P["Painter<br/>CanvasPainter, ImagePainter"]
    P --> G["gogpu/ui canvas<br/>gg, Vulkan"]
    G -->|events| H["HudHost widget"] --> M
```

- **Model.** The sampler goroutine sends snapshots over a channel; the scan walkers fill a `ScanNode` tree under a mutex. `App.tick` takes both into the plain model.
- **View and layout.** Each frame, the view functions build an element tree with the HUD DSL. A pure layout function then gives every element a box.
- **Painter.** `Render.kt` draws through `Painter`. It also records hit zones (tooltips, clicks) and texts (for `Ctrl+C`), and the next event is tested against them.
- **Cached layers.** `CanvasPainter` draws on the gogpu/ui canvas. Static layers such as the finished scan board are rasterised once on the CPU (`ImagePainter` over a `gg.Context`) and drawn as one image per frame.

## Sources

```
src/main/kotlin/eva/
  hud/        the HUD toolkit: markup DSL (Ui.kt, Style.kt), layout (Layout.kt), drawing and hit testing
              (Render.kt), HUD elements (Elements.kt, Shapes.kt), the gogpu/ui widget (Host.kt, CanvasPainter.kt)
  theme/      colour schemes and roles
  sys/        model, gopsutil sampler, demo source, sampler goroutine, process query, formatting
  settings/   settings model and JSON persistence
  scan/       Absolute Scan: offender rules, scan tree, parallel walker, demo tree, treemap, board plan
              and trace router (Board.kt), board drawing (BoardDraw.kt)
  App.kt      the plain model and its actions; Views.kt, Panels.kt, Overlays.kt the views; Main.kt
  ScanModel.kt, ScanView.kt   the scan view's state and markup
```

The whole UI is one gogpu/ui widget written in Kotlin (`HudHost`). Each frame, the view function reads the plain `App` model and builds an element tree. There is no state system: an event changes the model, and the next frame shows it. A pure layout function then gives every element a box, and drawing records hit zones that the next mouse event is tested against.

Views are written as markup. Elements are lower-case tags, styles are short tokens in the element's arguments, events are named arguments, and control flow is plain Kotlin (there is an example in the [README](../README.md)).

The tokens are typed functions and values: `p(10)`, `px`, `gap(8)`, `grow`, `grow(3)`, `basis`, `w`, `h`, `minW`, `justifyBetween`, `itemsCenter`, `gridCols(4)`, `gridCols(byWidth(narrow = 4, wide = 8))`, `gridCols(autoFit(150))`, `colSpan(2)`, `bg(Surface, 0.8)`, `fg(Ok)`, `border(Danger)`, `chamfer(12)`, `textSm`, `bold`, `cond(selected, bg(Accent, 0.3))` and `hover(bg(Frame, 0.2))`. An unknown token is a compile error. Colours are roles of the scheme (`Frame`, `Accent`, `Ok`, `Warn`, `Danger`, ...), never hex values in views. `wide(1150)` lets a view choose its structure by window width.

## Data, fonts and artwork

- The process table is read from `/proc/<pid>/stat` and `status` (`sys/ProcFs.kt`, one read of each per process and sample, cheaper than gopsutil's `Process` methods), so it is Linux-only. The ST column shows the kernel's state letter (R, S, D, Z, T, t, I, ...).
- Virtual network interfaces (veth, bridges, docker) are left out of the totals so container traffic is not counted twice.
- The HUD font is [Overpass Mono](https://github.com/RedHatOfficial/Overpass) 4.000, Regular and Bold (`fonts/ttf_mono/` of the Overpass repository at commit `c580d28`, the 3.0.5 release line), embedded in the binary. It is under the SIL Open Font License 1.1: `src/main/resources/fonts/OFL.txt`. It is the only font; no system font is used.
- 警告 is vector art, not text: `src/main/resources/icons/keikoku.svg` holds the outlines of the two glyphs from [Source Han Mono](https://github.com/adobe-fonts/source-han-mono) Bold 1.002 (tag `1.002`, © 2014-2019 Adobe), under the SIL Open Font License 1.1: `src/main/resources/icons/LICENSE-SourceHanMono.md`. `scripts/extract-keikoku.sh` writes it again (it downloads the font, checks its SHA-256, and runs fontTools 4.69.1 in a temporary venv).

## Debugging frames

`EVA_PERF=1` prints frame cost, frame gap and event-to-paint latency to stderr every two seconds. `EVA_PERF=trace` logs every mouse event and frame. `EVA_STRESS=1` asks for the next frame at once. `EVA_NOLAYER=1` draws cached layers live every frame.
The app sets `GOGC=40` so that the heap stays close to what is live; `GOGC` and `GOMEMLIMIT` in the environment work as in any Go program.
