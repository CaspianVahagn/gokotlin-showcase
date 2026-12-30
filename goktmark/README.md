# goktmark

A port of the Markdown parser [yuin/goldmark](https://github.com/yuin/goldmark) (v2.2.0, MIT) to Kotlin® for gokt, a compiler that turns Kotlin® source code into Go. It tries to show a real library written this way: one Kotlin® file per Go file, the same API, the same output, and what the Go costs.

## Run and test

Needs Go 1.26 or newer, JDK 25 and the compiler `gokt`.

```bash
gokt build && gokt test                                # Kotlin -> gen/, then the ported upstream tests
go build -o build/goktmark ./gen/cmd/goktmark
build/goktmark -gfm README.md                          # flags: -unsafe -xhtml -hardwraps -gfm -footnote
                                                       #        -deflist -typographer -autoheadingid -attribute
acceptance/run.sh build/goktmark                       # 3004 runs against the recorded output of goldmark
scripts/build.sh                                       # this and the same program on goldmark, into build/
scripts/bench.sh                                       # throughput of both (idle machine)
```

The [acceptance data](acceptance/README.md) holds 3004 runs recorded from goldmark: the CommonMark spec, goldmark's test files, written and random documents, hostile input and the command line. The result is in [acceptance/RESULT.md](acceptance/RESULT.md).

## Kotlin® and the Go it becomes

The renderer writes elements with a small inline DSL (`renderer/html/Html.kt`):

```kotlin
w.html {
    tag("a", {
        attr("href") {
            if (config.unsafe || !isDangerousURLBytes(dest)) {
                contextLinkURLWriter(rc).write(dest)
            }
        }
```

The Go is plain writes:

```go
w.WriteString("<a")
w.WriteString(` href="`)
if cmhtml.config.Unsafe || !IsDangerousURLBytes(dest) {
	ContextLinkURLWriter(rc).Write_(dest)
}
w.WriteString(`"`)
```

A value class with several fields is a Go struct value:

```kotlin
private value class ThematicBreakScan(val isBreak: Boolean, val mark: Byte, val pos: Int, val brk: Int)
```

```go
type thematicBreakScan struct {
	IsBreak bool
	Mark    int8
	Pos     int
	Brk     int
}
```

There is also a configuration DSL that goldmark does not have, `markdown { html { unsafe = true }; gfm() }` (`Markdown.kt`).

## Lines of code

The library without blank lines, comments, tests and the generated data tables, counted by `scripts/loc.sh` (run `scripts/fetch-reference.sh` first):

| | original Go | Kotlin® | generated Go |
|---|---:|---:|---:|
| library | 12250 | 9594 | 14151 |

The Kotlin® and generated Go columns include the configuration DSL (150 and 207 lines). The tests are 2879 lines of Go upstream and 2997 lines of Kotlin®, which also hold traces compared with upstream.

## Numbers

<!-- numbers -->
`RUNS=8 scripts/bench.sh`, original and port in turns on a Ryzen 7 3700X (8 cores, 16 threads), Linux, Go 1.27. The ranges are the lowest and the highest run, with typical machine noise. Speed of the port: above 1 the port is faster, below 1 the original.

| Input | goldmark | goktmark | Speed of the port | Allocations per run | Allocated memory per run |
|---|---:|---:|---:|---:|---:|
| CommonMark, 203 kB | 36 to 39 MB/s | 32 to 34 MB/s | 0.84 to 0.91 | 10,625 / 10,828 | 1.44 / 1.39 MB |
| GFM, 80 kB | 25 to 27 MB/s | 21 to 22 MB/s | 0.80 to 0.87 | 5,937 / 5,903 | 0.65 / 0.66 MB |

Allocations and memory: original / port. The stripped program has 3.4 MiB, the same one with goldmark 2.8 MiB.
<!-- /numbers -->

See the [overview](../README.md) for all projects.

## Differences and limits

- The output is the same, byte for byte, on the acceptance data. The port is slower than goldmark on both benchmark inputs and allocates more on some documents.
- A Kotlin® `MutableList` is a `*[]T` in Go, so a list field is an extra object and an extra pointer step where goldmark keeps a slice in the struct. `Node.source()` builds a new slice where goldmark returns a view, and each open link label is its own object where goldmark allocates them in chunks.
- `Byte` is signed, so the Go API takes `[]int8`, not `[]byte`. A Go caller converts with `rt.Int8s`.
- Some names differ from goldmark (`newParser`, `newRenderer`, `continueBlock`). Options are `fun interface` values, and the renderer configuration is not generic.
- Not ported: fuzz tests, `doc_test.go`, the `goldmark_v1_attribute` build tag, `_benchmark/`, `_tools/` (`tools/gentables` writes the tables) and the deprecated shared extension instances.

## Licences

goktmark is derived from goldmark and carries its licence, [LICENSE-goldmark](LICENSE-goldmark). The files in `testdata/` are described in [testdata/README.md](testdata/README.md).
