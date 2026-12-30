# gokt-physics

A small 2D rigid body engine and a game with a cannon, written only in Kotlin® for gokt, a compiler that turns Kotlin® source code into Go. The window comes from [gogpu](https://github.com/gogpu/gogpu), the drawing from [gg](https://github.com/gogpu/gg). It tries to show how little code a world, a game and its picture need when each has a small DSL. It has no original program to compare with.

![A shot hits the pyramid](docs/screenshots/hit.png)

| | |
|---|---|
| ![Start](docs/screenshots/start.png) | ![In flight](docs/screenshots/shot.png) |
| ![Level 2, Towers](docs/screenshots/towers.png) | ![Level 4, Temple](docs/screenshots/temple.png) |

## Run and test

Needs Go 1.27, JDK 25 and the compiler `gokt`.

```bash
gokt run                                   # the game
gokt test                                  # the tests
gokt run -- --bench                        # ticks per second without UI
gokt run -- --screenshot out.png --ticks 176 --shot 12,0.8 --shot 8,1   # a picture without a display
gokt run -- --auto 20                      # the window plays alone for 20 seconds
```

The mouse aims; hold and release the left button to fire. N is the next level, R restarts, F3 shows the numbers, Esc quits.

## Kotlin® and the Go it becomes

The world is a DSL (`demo/Arena.kt`, `physics/world/Level.kt`):

```kotlin
level("Pyramid") { pyramid(rows = 7) { wood box 1.m } }   // in the game

fun pyramid(rows: Int, at: Meters = 0.m, brick: () -> Brick) = stack(at) {
    for (n in rows downTo 1) course(n, brick = brick)
}
```

```go
func (l *LevelScope) Pyramid(rows int, at Meters, brick func() *Brick) {
	l.Stack(at, func(this *StackScope) {
		for n := rows; n >= 1; n-- {
			this.Course(n, NewMeters(0.02), brick)
		}
	})
}
```

The simulation goroutine sends hits without blocking. The Kotlin® `select { onSend(hits, h) {}; default {} }` is:

```go
select {
case si.Hits <- h:
default:
}
```

`30.m` and `9.mps` are value classes, a `float64` in Go. The threads and the steps of the engine are in [docs/architecture.md](docs/architecture.md).

## Lines of code

Without blank lines and comments, counted by `scripts/loc.sh`:

| Part | Kotlin® | generated Go |
|---|---:|---:|
| engine | 560 | 1040 |
| world DSL | 172 | 423 |
| game and simulation | 275 | 506 |
| UI DSL and window | 479 | 967 |
| demo (world, view, options, numbers, benchmark) | 509 | 955 |
| total | 2002 | 3899 |
| tests (53) | 716 | |

## Numbers

`gokt run -- --bench`: towers of ten boxes side by side, one box kicked every 30 ticks, nothing may sleep, one goroutine. Three runs on a Ryzen 7 3700X, with typical machine noise:

| Bodies | Contacts | Ticks per second | Per tick | Allocations per tick |
|---:|---:|---:|---:|---:|
| 50 | 140 | 14,100 to 14,400 | 0.07 ms | 0.75 |
| 200 | 731 | 2,020 to 2,070 | 0.48 to 0.50 ms | 0.18 |
| 500 | 1872 | 750 to 780 | 1.3 ms | 0 |

A tick lasts 8.3 ms at 120 per second. An allocation here is a pair of bodies that meets for the first time; the game also allocates one snapshot per tick. See the [overview](../README.md) for all projects.

## Differences and limits

- The generated Go is about twice as long as the Kotlin®: it includes constructors, `String`, `Equals` and `HashCode` of the value classes. Go written by hand would be shorter.
- [dyn4j](https://github.com/dyn4j/dyn4j) is a complete engine; this is not. Missing: convex polygons, capsules, segments, bodies of several shapes, joints, motors, sensors, collision filters, ray casts, forces and torques.
- No time of impact for single fast bodies (the world takes more passes instead), and a long box that spins very fast can pass through a thin one.
