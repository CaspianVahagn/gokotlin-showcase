# realworld-kmp

The server of [gokt-realworld](../gokt-realworld/) written again as an ordinary Kotlin Multiplatform project. It is the comparison project of this repository and is **not** built with gokt: it uses the Kotlin/JVM and Kotlin/Native compilers and Kotlin libraries, and shows what the same service takes without Go.

One code base gives three programs with the same flags and output. All three pass the acceptance test of gokt-realworld with the same result as gokt-realworld itself, 26 of 27 cases and one documented difference:

| Program in `build/dist/` | What it is |
|---|---|
| `realworld-native` | Kotlin/Native executable for linuxX64, release build; serves at most 960 connections at a time |
| `realworld-jvm` with `realworld.jar` | jar with all dependencies and its start script, needs Java 25 |
| `realworld-graal` | the same jar compiled by GraalVM `native-image`; needs glibc 2.34 or newer |

[report.md](report.md) compares speed, memory, builds, code and libraries of all of them with gokt-realworld, verdict first.

[gokt-tuned](gokt-tuned/) is gokt-realworld tuned for this comparison: the same answers, but another way to use the database connection and fewer garbage collections.

There is also a version on a Ktor server, as an example of the usual way to write this in Kotlin: routing, `ContentNegotiation` with kotlinx.serialization, `StatusPages`, `Authentication` and `CORS`, on Netty for the jar (`realworld-jvm-ktor` with `realworld-ktor.jar`) and the GraalVM program (`realworld-graal-ktor`), and on CIO for Kotlin/Native (`realworld-native-ktor-v3`). `-Pserver=ktor` builds it: it takes `src/ktor*` in place of `Main.kt` and uses the database, data classes, JWT check, flags and log of the other programs. It gives the same answers to ordinary requests, but its JSON has no newline at the end and it does not copy how Go answers odd input, so it does not pass the acceptance test. Build it with `scripts/build-bench.sh ktor` and then `graal-ktor`, test it with `scripts/test.sh ktor`.

## Build and test

Only Docker and git are needed. Every build runs in a container that is removed afterwards. The toolchains and downloads stay in images and volumes whose names start with `realworld-kmp-`, and nothing is installed in the home directory.

```bash
scripts/build.sh all            # or native, jvm, graal; MEMORY=8g CPUS=6 are the limits of a container
scripts/test.sh all             # unit tests on the JVM and Kotlin/Native, of both versions
scripts/accept.sh               # acceptance test of gokt-realworld against all three (needs go, sqlite3 and Java 25)
scripts/loc.sh                  # lines of code, next to gokt-realworld
scripts/clean-docker.sh         # removes the images and volumes of this project
```

```bash
build/dist/realworld-native -port 8080    # flags as gokt-realworld: -port, -jwt-secret, -db (empty = in memory)
```

`REALWORLD_CONNECTIONS=N` in the environment, for measurements, opens N connections to the database file of `-db` in WAL mode, so that several requests can read at once. gokt-realworld has the same variable. Without it there is one connection.

## Measurements

Start and load (Linux only, about two hours for all programs, on a machine that does nothing else):

```bash
scripts/build.sh all
scripts/build-bench.sh          # programs for x86-64-v3, gokt-tuned, the Ktor version, the jars with other settings, SQLite in C, the original Go program, and bench/
scripts/bench-all.sh <directory>
ONLY='^gokt' scripts/bench-all.sh <directory>    # only the programs whose names match, and the original
```

The first step of `bench-all.sh` checks that all programs give the same answers to the measured requests. `<directory>/tables.md` has the tables for the [report](report.md#measurements), `results.jsonl` every run. `build/dist/bench` can also measure one scenario; `bench/main.go` describes it.

The build times come from `scripts/bench-build.sh`, which needs the image of `docker/bench.Dockerfile`:

```bash
docker build -t realworld-kmp-bench -f docker/bench.Dockerfile ../gokt-realworld
scripts/bench-build.sh <directory>    # TARGETS='gokt jvm' for only some
```

`clean-docker.sh` leaves the base images on the machine, as other projects may use them. To remove them too:

```bash
docker rmi gradle:9.5.0-jdk25-noble ghcr.io/graalvm/native-image-community:25.0.2 golang:1.27.2-bookworm
```

## Where things are

| Path | Content |
|---|---|
| `src/commonMain/kotlin/conduit/*.kt` | program, routes, handlers |
| `.../sqlite`, `.../auth` | queries with the SQL of gokt-realworld, database access, JWT |
| `.../http` | HTTP/1.1 server on the sockets of ktor-network, routing |
| `.../json`, `.../golang` | JSON input with the rules and messages of Go, flags, log lines |
| `src/jvmMain`, `src/linuxX64Main` | program name, signals, output, memory statistics |
| `gokt-tuned/` | the tuned gokt service, a gokt project of its own |
| `src/jvmMain/resources/META-INF/native-image`, `src/ktorJvm/...` | options and reachability metadata for GraalVM |
| `scripts/jvm-tuned.options` | options of the tuned jars |
| `src/ktor`, `src/ktorJvm`, `src/ktorNative`, `src/ktorTest` | the Ktor version, its two engines and its tests |

## Licences

The program is derived from [realworld.go](https://github.com/raeperd/realworld.go) and carries its licence, [LICENSE-realworld.go.txt](LICENSE-realworld.go.txt). `src/commonMain/resources/schema.sql` and `openapi.yaml` are files of the original, embedded unchanged.
