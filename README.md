# gokt showcase

Nine programs written in [gokt](https://github.com/CaspianVahagn/gokotlin), a compiler that turns Kotlin® source code into Go. They are here to show two things: how much Kotlin such a program needs, and what the Go looks like that comes out of it. The generated Go of every project is committed in its `gen/` directory, so it can be read without installing anything.

gokt is an independent open source project, developed without funding or commercial interest. These programs show what it can do today, and they are built and tested with every release.

Five projects are ports of Go programs. They are compared with the original in lines of code, speed and memory, and both have to give the same answers on the same acceptance data. The other four have no original.

![eva-absolute-monitor](eva-absolute-monitor/docs/screenshots/full-hud-default.png)

## Projects

| Project | What it is | Original |
|---|---|---|
| [goktmark](goktmark/) | Markdown parser and renderer | [yuin/goldmark](https://github.com/yuin/goldmark) |
| [gokt-1brc](gokt-1brc/) | One Billion Row Challenge, ten revisions | [benhoyt/go-1brc](https://github.com/benhoyt/go-1brc) |
| [gokt-realworld](gokt-realworld/) | JSON web service with SQLite and JWT | [raeperd/realworld.go](https://github.com/raeperd/realworld.go) |
| [gokt-mqqt](gokt-mqqt/) | MQTT broker, 3.1.1 and 5.0 | [mochi-mqtt/server](https://github.com/mochi-mqtt/server) |
| [nats-gokt](nats-gokt/) | server of the NATS client protocol | [nats-io/nats-server](https://github.com/nats-io/nats-server) |
| [eva-absolute-monitor](eva-absolute-monitor/) | system monitor and disk explorer, desktop app | |
| [gokt-physics](gokt-physics/) | 2D physics engine and a game | |
| [3d-transform](3d-transform/) | turning solids with quaternions, desktop app | |
| [ray-trace](ray-trace/) | path tracer that writes PNG files | |

For comparison only, **not** built with gokt: [realworld-kmp](realworld-kmp/) is the service of gokt-realworld as an ordinary Kotlin Multiplatform project, as a Kotlin/Native program, a jar and a GraalVM native image, each also in a version on a Ktor server. Its [report](realworld-kmp/report.md) compares speed, memory, size, build time, code and libraries. For that comparison it also has [gokt-tuned](realworld-kmp/gokt-tuned/), a tuned copy of gokt-realworld that is built with gokt, and a jar with tuned settings.

## Lines of code

Without blank lines, comments and tests, counted by `scripts/loc.sh` in each project.

| Project | Kotlin | Original Go | Kotlin / original | Generated Go | Generated / original |
|---|---:|---:|---:|---:|---:|
| goktmark | 9,594 | 12,250 | 0.78 | 14,151 | 1.16 |
| gokt-1brc | 855 | 1,223 | 0.70 | 1,263 | 1.03 |
| gokt-realworld | 1,106 | 2,044 | 0.54 | 2,204 | 1.08 |
| gokt-mqqt | 3,075 | 6,144 | 0.50 | 6,927 | 1.13 |
| nats-gokt, shared features | 1,771 | 3,831 | 0.46 | 2,820 | 0.74 |
| eva-absolute-monitor | 6,948 |  |  | 12,329 |  |
| gokt-physics | 2,002 |  |  | 3,899 |  |
| 3d-transform | 735 |  |  | 1,824 |  |
| ray-trace | 426 |  |  | 997 |  |

- goktmark without the generated data tables, gokt-realworld without the 952 lines that sqlc writes for the original.
- gokt-mqqt is compared with the files of mochi-mqtt that do the same work. The match is approximate, and mochi-mqtt does more in them.
- nats-server is a far larger program (116,399 lines in `server/`). Its row counts only the lines that both servers ran for the same workload, which is an estimate. All of nats-gokt is 2,694 lines of Kotlin and 5,585 of Go.

## Same answers

Each port has an `acceptance/` directory: inputs, and the answers that the unmodified original gave to them. `acceptance/run.sh` runs a program against them. The original passes all of its own cases; the ports are measured by the same script.

| Project | Cases | Same answer | Documented differences |
|---|---:|---:|---:|
| goktmark | 3004 | 3004 | 0 |
| gokt-1brc | 679 | 679 | 0 |
| gokt-realworld | 27 | 26 | 1 |
| gokt-mqqt | 143 | 111 | 32 |
| nats-gokt | 103 | 103 | 0 |

Most of the differences of gokt-mqqt follow the text of the MQTT standard more strictly; each is listed with its reason in `acceptance/cases/documented.tsv`. The one of gokt-realworld is the name of a Go type in an error message.

## Speed

Original and port in turns on the same machine, a Ryzen 7 3700X (8 cores, 16 threads), Linux, Go 1.27. The ranges are the lowest and the highest run, with typical machine noise. Speed of the port: above 1 the port is faster, below 1 the original. Each project has its script (`scripts/bench.sh`) and the full table in its README.

| Project | What | Original | Port | Speed of the port |
|---|---|---:|---:|---:|
| goktmark | CommonMark, 203 kB | 36 to 39 MB/s | 32 to 34 MB/s | 0.84 to 0.91 |
|  | GFM, 80 kB | 25 to 27 MB/s | 21 to 22 MB/s | 0.80 to 0.87 |
| gokt-1brc | r1, the simple version, 100 million rows | 19.2 to 19.7 s | 24.0 to 24.1 s | 0.80 to 0.82 |
|  | r4, own number parser | 4.5 s | 4.3 to 4.4 s | 1.02 to 1.04 |
|  | r8, all cores | 1.83 to 1.99 s | 3.02 to 3.08 s | 0.59 to 0.66 |
|  | r10, the fastest one, all cores | 0.20 to 0.22 s | 0.23 to 0.25 s | 0.84 to 0.94 |
| gokt-realworld | list of articles, requests | 1,363 to 1,441/s | 1,260 to 1,367/s | 0.91 to 1.00 |
|  | one article, requests | 3,460 to 3,643/s | 3,785 to 3,904/s | 1.07 to 1.09 |
|  | login, requests | 7,292 to 7,927/s | 7,464 to 8,138/s | 0.95 to 1.12 |
| gokt-mqqt | one to one, QoS 0 | 26,170 to 31,230/s | 25,270 to 31,550/s | 0.85 to 1.21 |
|  | one to one, QoS 1 | 26,570 to 26,780/s | 27,180 to 27,370/s | 1.02 to 1.03 |
|  | one to one, QoS 2 | 13,720 to 14,090/s | 9,980 to 10,140/s | 0.71 to 0.73 (equal window: 0.97 to 0.99) |
|  | one to 100, QoS 0 | 315,000 to 317,000/s | 513,000 to 526,000/s | 1.62 to 1.66 |
|  | one to 100, QoS 1 | 140,000 to 141,000/s | 128,000 to 130,000/s | 0.91 to 0.92 (equal window: 1.26 to 1.29) |
|  | 100 to one, QoS 1 | 2,580 to 2,820/s | 1,450 to 1,740/s | 0.53 to 0.67 (equal window: 1.25 to 1.50) |
| nats-gokt | one to one, 16 B | 1.40 M to 2.02 M/s | 2.23 M to 2.95 M/s | 1.37 to 1.92 |
|  | one to one, 1024 B | 866 k to 1.13 M/s | 860 k to 889 k/s | 0.78 to 1.00 |
|  | one to many, 16 B | 279 k to 281 k/s | 570 k to 598 k/s | 2.03 to 2.14 |
|  | one to many, 1024 B | 145 k to 150 k/s | 264 k to 283 k/s | 1.76 to 1.91 |
|  | request and reply, 16 B | 7.0 k to 7.8 k/s | 8.0 k to 9.3 k/s | 1.06 to 1.25 |
|  | request and reply, 1024 B | 7.0 k to 9.0 k/s | 7.3 k to 8.1 k/s | 0.90 to 1.07 |

- **gokt-mqqt, equal window:** the port allows 64 unacknowledged messages per client, mochi-mqtt up to 8192. The second value is measured with 64 for both.
- **nats-gokt:** nats-server checks for accounts, clustering, JetStream and more on the way of each message, and the port has none of it. A part of the difference comes from that, not from the language.

The programs without an original: a tick of the physics engine takes about 0.07 ms with 50 bodies and 1.3 ms with 500, without allocations once the bodies have met. A picture of ray-trace (1280 x 720, 256 paths per pixel) takes 16.5 to 17.3 seconds on 8 cores.

## Memory and size

| Project | What | Original | Port |
|---|---|---:|---:|
| goktmark | allocations for the 203 kB document | 10,625 | 10,828 |
|  | memory allocated for it | 1.44 MB | 1.39 MB |
|  | program, stripped | 2.8 MiB | 3.4 MiB |
| gokt-1brc | program, stripped | 2.0 MiB | 2.4 MiB |
| gokt-realworld | program, stripped | 11.3 MiB | 11.4 MiB |
| gokt-mqqt | peak memory, one to one, QoS 0 | 18 MB | 20 MB |
|  | peak memory, one to 100, QoS 0 | 28 MB | 38 MB |
|  | peak memory, 10,000 retained messages | 316 MB | 38 MB |
|  | program, stripped, the port with SQLite | 8.9 MiB | 12.0 MiB |

## Where it costs something

- **Classes are pointers.** A Kotlin class becomes a Go pointer to a struct, so a value that Go code keeps in a map or a slice is an object of its own here. This is why r1 and r8 of gokt-1brc are slower: one allocation per row. A `value class` or a different structure avoids it, as r2 shows.
- **Lists in fields.** A `MutableList` in a field is a pointer to a slice, one more object and one more step for each access. This is one reason why goktmark parses at about 0.8 to 0.9 of the speed of goldmark.
- **Tuned loops.** Go written by hand for the last bit of speed stays ahead. The fastest revisions of gokt-1brc keep a few bounds checks that the original avoids.
- **Slowest requests.** gokt-realworld answers the median request faster, but its slowest percent of reads takes about twice as long as in the original. The port runs each read in a transaction, which holds the one database connection longer; this is the likely reason.
- **Exceptions.** A failing call is a panic that is recovered, where Go code returns an error. When something fails, this costs more than a returned error.
- **More Go than by hand.** The generated Go is 1.03 to 1.16 times as long as the Go original in four of the five ports. A `data class` gets `String`, `HashCode` and `Equals`, used or not, and `when` and `?:` need temporaries. Programs become somewhat larger too.

## Where it wins something

- **Less code to write and read.** The five ports need 46 to 78 % of the lines of their originals. Data classes, sealed types, `when`, null safety, extension functions and collection operations say in one line what takes several in Go.
- **The Go is ordinary Go.** Structs, methods, slices, maps, goroutines and `defer`, formatted by gofmt and without complaints from `go vet`. Local names stay, and `//line` comments lead back to the Kotlin line. It can be read, debugged and profiled with the usual Go tools.
- **The safeguards are always there.** Careful Go repeats the same few lines everywhere, and after the hundredth time one of them is easily forgotten. Here the compiler or the library writes them:
  - An error that a Go function returns becomes an exception, not a second result that is easy to overlook.
  - `lock.withLock { }` always unlocks, also after a failure. All 106 unlocks in the generated Go of these projects are deferred.
  - `db.transaction { }` commits at the end and rolls back on every other way out.
  - A value that can be null has to be handled before it is used, or the program does not compile. A `when` over a sealed type names every case.
- **Concurrency in blocks.** `group { go { } }` waits for all its goroutines, tells the others to stop when one fails (it cancels their context) and hands the failure to the caller. `select` with `onDone`, `onAfter` and `onTick` makes cancelling and timeouts one line each. This closes the usual gaps: a missing `Wait`, a goroutine that nobody stops, a lock that stays closed after an error. It does not make shared data safe by itself, so Go's race detector is still worth running. It finds nothing in the tests of gokt-mqqt, nats-gokt and 3d-transform.

## Build

Every project is a separate one with its own `gokt.yaml` and `go.mod`. It needs Go 1.26 or newer, JDK 25 and the compiler `gokt`; the JDK is only used while compiling.

```bash
cd goktmark
gokt build        # Kotlin -> gen/
gokt test
```

To run the committed Go without the Kotlin compiler, `go build ./gen/cmd/...` in a project is enough.

## Licence

Apache 2.0, see [LICENSE](LICENSE). The ports are derived from their originals and carry those licences next to their README.
