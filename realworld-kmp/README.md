# realworld-kmp

The server of [gokt-realworld](../gokt-realworld/) written again as an ordinary Kotlin Multiplatform project. It is the comparison project of this repository and is **not** built with gokt: it uses the Kotlin/JVM and Kotlin/Native compilers and Kotlin libraries, and shows what the same service takes without Go.

One code base gives three programs with the same flags and output. All three pass the acceptance test of gokt-realworld with the same result as gokt-realworld itself, 26 of 27 cases and one documented difference:

| Program in `build/dist/` | What it is |
|---|---|
| `realworld-native` | Kotlin/Native executable for linuxX64, release build; serves at most 960 connections at a time |
| `realworld-jvm` with `realworld.jar` | jar with all dependencies and its start script, needs Java 25 |
| `realworld-graal` | the same jar compiled by GraalVM `native-image`; needs glibc 2.34 or newer |

[report.md](report.md) compares the code, the libraries and the work per target with gokt-realworld.

## Build and test

Only Docker and git are needed. Every build runs in a container that is removed afterwards. The toolchains and downloads stay in images and volumes whose names start with `realworld-kmp-`, and nothing is installed in the home directory.

```bash
scripts/build.sh all            # or native, jvm, graal; MEMORY=8g CPUS=6 are the limits of a container
scripts/test.sh all             # unit tests on the JVM and Kotlin/Native
scripts/accept.sh               # acceptance test of gokt-realworld against all three (needs go, sqlite3 and Java 25)
scripts/loc.sh                  # lines of code, next to gokt-realworld
scripts/clean-docker.sh         # removes the images and volumes of this project
```

```bash
build/dist/realworld-native -port 8080    # flags as gokt-realworld: -port, -jwt-secret, -db (empty = in memory)
```

The measurements of the [report](report.md#measurements) come from `bench/` (start and load, Linux only) and `scripts/bench-build.sh`, which needs the image of `docker/bench.Dockerfile`:

```bash
docker build -t realworld-kmp-bench -f docker/bench.Dockerfile ../gokt-realworld
scripts/bench-build.sh /tmp/builds
(cd bench && go build -o ../build/bench .)
build/bench start -n 20 native=build/dist/realworld-native jvm=build/dist/realworld-jvm
build/bench load -scenario article native=build/dist/realworld-native jvm=build/dist/realworld-jvm
```

`clean-docker.sh` leaves the two base images on the machine, as other projects may use them. To remove them too:

```bash
docker rmi gradle:9.5.0-jdk25-noble ghcr.io/graalvm/native-image-community:25.0.2
```

## Where things are

| Path | Content |
|---|---|
| `src/commonMain/kotlin/conduit/*.kt` | program, routes, handlers |
| `.../sqlite`, `.../auth` | queries with the SQL of gokt-realworld, database access, JWT |
| `.../http` | HTTP/1.1 server on the sockets of ktor-network, routing |
| `.../json`, `.../golang` | JSON input with the rules and messages of Go, flags, log lines |
| `src/jvmMain`, `src/linuxX64Main` | program name, signals, output, memory statistics |
| `src/jvmMain/resources/META-INF/native-image` | options and reachability metadata for GraalVM |

## Licences

The program is derived from [realworld.go](https://github.com/raeperd/realworld.go) and carries its licence, [LICENSE-realworld.go.txt](LICENSE-realworld.go.txt). `src/commonMain/resources/schema.sql` and `openapi.yaml` are files of the original, embedded unchanged.
