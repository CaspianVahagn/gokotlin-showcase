# The same service with gokt and with Kotlin Multiplatform

[gokt-realworld](../gokt-realworld/) is Kotlin that gokt turns into Go source code. This directory holds the same service as an ordinary Kotlin Multiplatform project, built three ways: with Kotlin/Native, as a jar, and as a GraalVM native image of that jar. This report compares code, libraries and effort. Speed, sizes and build times are in [Measurements](#measurements).

Two things to know before reading the comparison:

- **The HTTP server is written by hand.** The Kotlin project does not use the server engine of Ktor, only its sockets. The reason is the acceptance test, see [HTTP](#http). A usual Kotlin service would use Ktor or a similar framework, have fewer lines than this one and answer malformed requests in its own way.
- **The acceptance test favours gokt.** Its answers were recorded from a Go program, and gokt-realworld uses the same Go libraries as that program. What it gets for free there (Go's texts for JSON and flag errors, the layout of Go's log lines, `net/http`'s reaction to broken requests) had to be written again here. More than half of the lines of this project stand in for Go's standard library in this way. They say nothing about Kotlin Multiplatform as such.

## Approach

One Gradle module with the targets `jvm` and `linuxX64`. The jar and the native image come from the same JVM classes. The handlers and queries were ported from gokt-realworld with the same names, the same SQL and the same order of checks.

| Source set | Content |
|---|---|
| `commonMain` | everything but the points below |
| `jvmMain`, `linuxX64Main` | `main` and the program name, writing to stdout and stderr, SIGINT and SIGTERM, reading a text column, memory statistics for `/debug/vars`, the thread pool for waiting on sockets and the number of connections |
| `linuxX64Main` only | `signals.def`: 20 lines of C, because a signal handler may not run Kotlin code |

`schema.sql` and `openapi.yaml` are embedded as string constants by a small Gradle task, since Kotlin/Native has no resources. The database settings are those of gokt-realworld: one connection, one transaction per request, `foreign_keys=ON`, no statement cache and no other cache.

## Differences in the code

### HTTP

gokt-realworld uses `net/http`. The Kotlin project reads and writes HTTP/1.1 itself on the sockets of `ktor-network`, in `http/Server.kt` and `http/Reader.kt`.

The first plan was Ktor's CIO engine. It parses a request before any code of the application runs, and it answers what it cannot parse by itself. The recorded behaviour needs control over that part: the text of a 400, 431, 501 or 505, a JSON error for a body that ends too early, `100 Continue` only when the handler reads the body, and `Content-Length` or chunks depending on the size of the response. The sources of ktor-server-cio 3.6.3 offer no hook for these. The engine was ruled out by reading its sources, not by a trial.

```kotlin
// gokt-realworld
val server = Server()
server.addr = ":$port"
server.handler = route(log, version, db, jwtSecret)
server.readHeaderTimeout = 10.seconds
```

```kotlin
// realworld-kmp: one coroutine per connection
val head = withTimeoutOrNull(HEADER_TIMEOUT) {
    if (!input.fill()) throw ConnectionGone()
    active = true
    readHead(input, skipLineEnds = previousMethod == "POST")
} ?: return
```

A response is a value here and a stream in Go. That makes the middleware shorter: `accesslog` needs no wrapper that records the status.

```kotlin
// gokt-realworld
val wr = ResponseRecorder(w)
next.serveHTTP(wr, r)
log.infoContext(r.context(), "accessed", ..., attr("status", wr.status), attr("bytes", wr.numBytes))

// realworld-kmp
val response = next(request)
log.info("accessed", ..., "status" to (response.status ?: 0), "bytes" to response.body.size)
```

### Routing

The route table looks the same in both. `Mux.kt` is written by hand with the rules of Go's `ServeMux`: redirects to the clean path, 405 with `Allow`, a literal segment before a wildcard.

### JSON

Responses are written by kotlinx.serialization from `@Serializable` classes, and one pass afterwards escapes `<`, `>` and `&` as Go does.

Request bodies are read by hand, in `json/`. kotlinx.serialization reports errors in its own words, and it differs on input that Go accepts: names in another case, repeated keys, data behind the first value.

```kotlin
// gokt-realworld
@GoTags("json")
class UserPostFields(var username: String = "", var email: String = "", var password: String = "")

// realworld-kmp: the type name appears in Go's error messages
private class UserPostFields : JsonStruct("main.UserPostFields") {
    val username by string()
    val email by string()
    val password by string()
}
```

### SQL

The SQL is identical. Reading a row is shorter, because a statement returns values where `Rows.scan` fills pointers:

```kotlin
// gokt-realworld
var articleId = 0L
var name = ""
scan(ptr(articleId), ptr(name))
ArticleTag(articleId, name)

// realworld-kmp
ArticleTag(getLong(0), getText(1))
```

`Database.kt` adds what `database/sql` provides: transactions, parameters, one user at a time (a `Mutex`), and running a script of several statements, of which the driver executes only the first. It also builds the error texts of the Go driver, `constraint failed: UNIQUE constraint failed: articles.slug (2067)`, from the code and message of the exception.

Times stay the text that SQLite stores. The Go driver turns them into `time.Time`, and the handlers format them again.

SQLite itself is not the same build: 3.50.1, compiled from C, here, 3.50.4 translated from C to Go in `modernc.org/sqlite`.

### JWT

gokt-realworld uses `golang-jwt`. This project has no JWT library: `auth/Jwt.kt` writes and checks the token by hand, in fewer than 100 lines, and takes only the HMAC from KotlinCrypto. The Base64 decoder is by hand too, because Go ignores unused bits of the last character and `kotlin.io.encoding` refuses them.

### Log, flags

`log/slog` and `flag` have no counterpart that writes the same output, so both are small classes in `golang/`.

### Signals

```kotlin
// gokt-realworld
val (ctx, cancel) = notifyContext(parent, SIGINT, SIGTERM)
onDone(ctx) { ... server.shutdown(shutdownCtx) }

// realworld-kmp
signal.await()
server.shutdown(10.seconds)
```

`ShutdownSignal` is `sun.misc.Signal` on the JVM. On Kotlin/Native it is a C handler that writes to a pipe and a thread that waits at the other end.

### Concurrency

Go has a goroutine per connection and blocking calls. Here it is a coroutine per connection and suspending calls, so `Handler` is a `suspend` function type. SQLite calls block their thread in both. A client that goes away cancels its running query in gokt-realworld, through the request's context; here the query runs to its end.

### Errors

Both throw an `ApiException` and turn it into a response in one place, `guarded`. In Go that throw is a panic, and an exception must not leave a function that Go calls. Here an exception may cross every layer, and the only rule is to let `CancellationException` pass.

## Lines of code

Without blank lines and comments, counted by `scripts/loc.sh`. Tests, the schema and the OpenAPI file are left out.

| Part | gokt-realworld | realworld-kmp |
|---|---:|---:|
| main, middleware, health, debug pages | 246 | 190 |
| User.kt | 131 | 109 |
| Profile.kt | 53 | 43 |
| Article.kt | 224 | 208 |
| Comment.kt | 78 | 68 |
| Tag.kt | 14 | 11 |
| auth (JWT) | 24 | 96 |
| queries | 300 | 202 |
| **subtotal, the application** | 1,070 | 927 |
| database access, driver errors |  | 118 |
| HTTP server, routing, URLs |  | 620 |
| JSON reading, errors, escapes |  | 296 |
| flags, log, durations, quoting |  | 227 |
| declarations of the platform parts |  | 12 |
| `jvmMain` |  | 36 |
| `linuxX64Main` with `signals.def` |  | 79 |
| **total** | 1,070 | 2,315 |

The code of the application itself is shorter here, mostly because rows are read with less text. The JWT part is longer, as the library is missing.

By source set, `commonMain` has 2,200 lines, `jvmMain` 36 and `linuxX64Main` 79. Counted apart:

| | gokt-realworld | realworld-kmp |
|---|---:|---:|
| build files | 49 | 103 |
| Docker files |  | 5 |
| scripts to build, test and clean | 11 | 57 |
| GraalVM options and metadata, recorded by a tool |  | 158 |

gokt-realworld also has 2,238 lines of generated Go in `gen/`. The unit tests here have 288 lines and cover only the parts written by hand; the tests of gokt-realworld were not ported.

## Third-party libraries

### gokt-realworld (`go.mod`)

| Module | Version | Licence | Why |
|---|---|---|---|
| github.com/CaspianVahagn/gokotlin/rt | v0.22.2-alpha | Apache-2.0 | runtime support of gokt |
| github.com/golang-jwt/jwt/v5 | v5.3.1 | MIT | tokens |
| modernc.org/sqlite | v1.40.1 | BSD-3-Clause | SQLite without cgo |

10 more modules come with them (`// indirect`).

### realworld-kmp

| Library | Version | Licence | Why |
|---|---|---|---|
| io.ktor:ktor-network | 3.6.3 | Apache-2.0 | sockets for both targets |
| kotlinx-coroutines-core | 1.11.0 | Apache-2.0 | connections, timeouts, locks |
| kotlinx-serialization-json | 1.13.0 | Apache-2.0 | JSON output, claims of a token |
| kotlinx-datetime | 0.9.1 | Apache-2.0 | `Date` header, local time in the log |
| androidx.sqlite:sqlite-bundled | 2.7.1 | Apache-2.0 | SQLite, compiled in |
| org.kotlincrypto.macs:hmac-sha2 | 0.8.0 | Apache-2.0 | HMAC for the tokens |

The direct libraries are the same for all targets. With them come 17 more on the JVM and in the native image, and 17 on Kotlin/Native, besides the Kotlin standard library. Tests use `kotlin-test`.

### Written by hand, part of Go's standard library

HTTP/1.1 server, routing, URL and query parsing, clean paths, JSON input with positions and messages, flags with usage text, JSON log lines, text of durations, quoting, transactions around a connection, graceful shutdown. From third-party Go modules: the JWT rules and the error texts of the SQLite driver.

`/debug/vars` and `/debug/pprof/` exist, but only with the command line and a few memory numbers. The profiles of Go have no counterpart, and `/debug/pprof/profile` and `/trace` answer 501.

### The other way round

- `Regex`, `lowercase`, collections and string building are in Kotlin's standard library in both projects.
- Rows need no pointers, responses need no recorder, and there is no class for a value that a request context carries.
- The commit of the build is recorded by the Go toolchain. Here `scripts/build.sh` asks git and passes it to Gradle.

## Obstacles

### All targets

- `hmac-sha2` refuses an empty key, and an empty `-jwt-secret` is allowed. HMAC fills keys with zeros, so one zero byte is the same key.

### Jar

- The usage text shows the path of the program, which a JVM does not know. The start script passes it as a system property and uses `exec`, so that signals reach the JVM.
- `sqlite-bundled` carries its C library for four platforms. The jar keeps the one for Linux x86-64. At start it is copied to a temporary file and loaded from there.

### Kotlin/Native

- **Connections are limited to 960 at a time.** On Kotlin/Native, `ktor-network` waits for sockets with `select()`, which only knows descriptors below 1024. A higher one would end its loop with an exception, and with it the server. The server therefore accepts 960 connections and leaves further ones in the queue of the socket until another one closes. This is a property of the target: the jar, the native image and gokt-realworld wait with `epoll` and set no such limit. In a trial with 1,300 open connections 960 were answered at once and the other 340 after those had closed.
- The first program did not start on a current Arch Linux: `error while loading shared libraries: libcrypt.so.1: cannot open shared object file`. `platform.posix` links this library although nothing here uses it. `linkerOpts("--as-needed")` leaves it out.
- `getText` of the native SQLite driver reads a column as a C string, so a text ended at the first U+0000. Three acceptance cases failed on that. `linuxX64Main` reads the bytes of the column with `getBlob` instead.
- An exception that leaves a coroutine ends the whole program, where the JVM only prints it. The server catches everything that a broken connection can throw.
- The signal handler had to be C, see [Signals](#signals).
- The toolchain (compiler, LLVM, a sysroot) is downloaded on the first build. It lives in the Docker volume `realworld-kmp-konan`.
- The program needs only glibc 2.14 or newer, as Kotlin/Native links against an old sysroot.

### GraalVM native image

- The image was built and passed on the first try, because the metadata came first: the tracing agent of GraalVM recorded it while the jar answered a few hundred requests. It covers the classes that the SQLite library calls through JNI and the library itself as a resource. The agent sees only what happens during the recording, so a new library or a new path needs a new recording.
- Like the jar, the program copies its SQLite library to a temporary file at start and loads it, so it is not entirely one file.
- It is linked against the glibc of the build image and needs 2.34 or newer, and zlib.
- The defaults of `native-image` were kept, with `-O2` and `--no-fallback`.

## Acceptance

`acceptance/run.sh` of gokt-realworld, unchanged: 27 cases with 1562 responses, plus logs, exit codes and database contents.

| Program | Result |
|---|---|
| gokt-realworld | 26/27 passed, 1 documented difference |
| `realworld-native` | 26/27 passed, 1 documented difference |
| `realworld-jvm` | 26/27 passed, 1 documented difference |
| `realworld-graal` | 26/27 passed, 1 documented difference |

The transcripts that the test keeps (`OUT=<dir>`) were compared as well: all 27 are byte for byte the same for the four programs. The test masks times, latencies, ports and the like before it writes them.

The documented difference is `hostile/wrong-type-of-the-user`, the same as in gokt-realworld: for `{"user": 5}` the message names a Go type, an anonymous struct in the original. This project gives its classes the type names of gokt-realworld on purpose, and the transcript of this case is the same for all four programs. It does not count as an independent result.

The cases do not cover everything. A script also sent random connections with broken JSON, paths, headers, chunks and tokens to both sides and compared the answers with those of gokt-realworld: about 14,000 to the jar, 1,500 to the native program and 800 to the native image. It found several differences, which were fixed. These are known and remain:

- When a client goes away, gokt-realworld cancels its query. This project finishes it.
- gokt-realworld answers as soon as the first JSON value is complete or broken. This project reads the whole body first, so a client that stalls behind a complete value waits. With `Expect: 100-continue` and broken JSON, gokt-realworld may close the connection where this one keeps it.
- Bytes in a path that are neither escaped nor valid UTF-8 come back as U+FFFD in the `Location` of a redirect.

## Measurements

Taken on 2026-12-30 on an idle AMD Ryzen 7 3700X (8 cores, 16 threads, 32 GB), Linux 7.3, with gokt 0.22.3-alpha, Go 1.27.2, Kotlin 2.5.0, Temurin 25.0.x and GraalVM Community 25.0.2. All settings are the defaults of each toolchain. The numbers are medians; no request failed. The tools are in `bench/` and `scripts/bench-build.sh`.

**In short:** the jar has the highest throughput and the shortest builds, and needs a Java runtime, the longest start and the most memory. Kotlin/Native keeps up with the jar at full load on eight threads and has the smallest file, with builds of about a minute. GraalVM starts fast and needs little memory; its builds take most CPU time and memory. gokt starts fastest, needs the least memory and rebuilds in a few seconds, and has the lowest throughput at full load on eight threads.

### Size and start

| | gokt | Kotlin/Native | jar | GraalVM |
|---|---:|---:|---:|---:|
| program, MB | 18.2 | 7.3 | 7.9 | 28.2 |
| without symbols, MB | 11.9 | 5.6 | | 28.2 |
| with what it needs to run, MB | 18.2 | 7.3 | 51 | 28.2 |
| start until the first answer, ms (lowest to highest of 31) | 6.8 (6.1 to 9.3) | 13.6 (12.2 to 15.0) | 282 (257 to 300) | 9.5 (8.7 to 11.3) |
| CPU time of the start, ms | below 10 | 10 | 580 | below 10 |
| memory after the start, MB | 14 | 28 | 101 | 26 |
| stop after SIGTERM, ms | 2 | 105 | 11 | 3 |

The 51 MB are the jar and a runtime made with `jlink` from the four modules that it uses. A complete JDK is several times larger. The native programs need the C library of the system, the gokt program needs nothing.

### Throughput at full load

16 clients without a pause, the server on four cores (eight threads), the clients on the other four, a new process for each run, 15 s of warm-up, 10 s measured, four runs in turns.

| Requests per second | gokt | Kotlin/Native | jar | GraalVM | original Go program |
|---|---:|---:|---:|---:|---:|
| one article | 3,772 | 11,687 | 11,432 | 9,016 | 3,646 |
| list of 20 articles | 1,154 | 2,997 | 2,867 | 2,134 | 1,226 |
| login | 6,305 | 16,782 | 19,990 | 14,097 | 7,436 |
| new article | 1,409 | 3,575 | 3,618 | 2,929 | 1,423 |

| Latency, p50 / p99 in ms | gokt | Kotlin/Native | jar | GraalVM |
|---|---:|---:|---:|---:|
| one article | 3.0 / 18.3 | 1.2 / 2.8 | 1.4 / 1.6 | 1.7 / 3.0 |
| list of 20 articles | 9.9 / 59.8 | 5.2 / 7.2 | 5.6 / 5.9 | 7.4 / 9.2 |
| login | 1.8 / 10.9 | 0.7 / 2.7 | 0.8 / 1.0 | 1.1 / 2.0 |
| new article | 8.2 / 48.6 | 4.3 / 6.5 | 4.5 / 4.8 | 5.3 / 7.7 |

| CPU time per request, microseconds (cores in use) | gokt | Kotlin/Native | jar | GraalVM |
|---|---:|---:|---:|---:|
| one article | 388 (1.5) | 314 (3.7) | 261 (3.0) | 342 (3.1) |
| list of 20 articles | 1,157 (1.3) | 885 (2.6) | 592 (1.7) | 792 (1.7) |
| login | 252 (1.6) | 245 (4.1) | 158 (3.1) | 211 (3.0) |
| new article | 930 (1.3) | 731 (2.6) | 552 (2.0) | 733 (2.1) |

| Memory under this load, MB (mean / highest) | gokt | Kotlin/Native | jar | GraalVM |
|---|---:|---:|---:|---:|
| one article | 23 / 23 | 123 / 140 | 449 / 451 | 34 / 75 |
| new article | 33 / 36 | 133 / 139 | 460 / 464 | 48 / 77 |

The jar takes what the machine offers: its heap may grow to a quarter of the 32 GB, and nothing here made it collect earlier. With a limit it would use less.

**The jar warms up quickly.** In its first half second it answers about a third of its later rate for one article, after three seconds the full one. The other three have nearly their full speed at once.

### The same on one core

As in a small container. Two runs, otherwise as above.

| Requests per second | gokt | Kotlin/Native | jar | GraalVM | original Go program |
|---|---:|---:|---:|---:|---:|
| one article | 6,395 | 4,083 | 10,064 | 6,266 | 6,375 |
| list of 20 articles | 2,152 | 2,307 | 5,172 | 3,249 | 2,254 |

Go is faster on one core than on eight threads, and so is the jar with the list.

### Why Go is slow here on several cores

It is not the code that gokt generates: the original Go program has nearly the same rate. Three experiments with the gokt program at one article per request:

| Program | Requests per second | CPU time per request |
|---|---:|---:|
| as above | 3,767 | 391 microseconds |
| with SQLite in C (`mattn/go-sqlite3`) instead of SQLite translated to Go | 4,029 | 404 microseconds |
| with `GOMAXPROCS=1` | 6,302 | 151 microseconds |

The service has one database connection, because an in-memory database lives in one. Every request waits for it. With several threads the connection goes from one core to another for each request, and that costs more than half of the CPU time; with one thread it stays. The SQLite library matters less for reading and more for writing (2,331 new articles per second in C against 1,431). A Go service with a pool of connections to a database server does not have this bottleneck, and this comparison says nothing about it.

Login is the one request where gokt is clearly behind the original Go program (6,480 against 7,436 in the same series, 13 % less).

### CPU and memory at 500 requests per second

The same load for all, which each of them can hold easily.

| | gokt | Kotlin/Native | jar | GraalVM |
|---|---:|---:|---:|---:|
| one article: p50 / p99, ms | 0.4 / 0.5 | 0.4 / 0.5 | 0.3 / 0.4 | 0.4 / 0.4 |
| one article: CPU per request, microseconds | 457 | 382 | 615 | 445 |
| one article: memory, MB | 20 | 38 | 332 | 68 |
| list: p50 / p99, ms | 1.0 / 1.5 | 0.7 / 1.0 | 0.5 / 0.7 | 0.6 / 0.7 |
| list: CPU per request, microseconds | 1,241 | 683 | 720 | 670 |
| list: memory, MB | 20 | 42 | 368 | 64 |

### Builds

Each in a new container with 8 threads and 8 GB, downloads present, no network, three runs. "Cold" starts from the sources only: nothing built, no daemon, an empty Go build cache. "Change" is another text in one handler. gokt means `gokt build` and `go build`. The time of GraalVM includes the jar that it starts from.

| | gokt | Kotlin/Native | jar | GraalVM |
|---|---:|---:|---:|---:|
| cold, s | 30.2 | 61.9 | 15.8 | 51.6 |
| change, daemon warm, s | 5.6 | 49.5 | 4.0 | 40.1 |
| change, no daemon, s | 10.4 | 60.0 | 15.7 | 51.1 |
| nothing changed, daemon warm, s | 0.1 | 0.8 | 0.7 | 35.9 |
| CPU time cold, s | 122 | 144 | 58 | 299 |
| CPU time of a change, daemon warm, s | 17 | 118 | 15 | 258 |
| highest memory cold, MB | 1,664 | 1,814 | 1,246 | 2,633 |
| highest memory of a change, daemon warm, MB | 1,132 | 2,487 | 1,667 | 3,081 |

- The cold build of gokt compiles Go's standard library and SQLite too; Go keeps both in its cache afterwards.
- `native-image` always runs in full: the script calls it directly, without a check for changes.
- The start-up cache of the gokt compiler (made once by `gokt setup`, about 15 s) counts as part of the installation, like the Kotlin/Native toolchain.
- Memory is what the processes of the build use, without the page cache, measured five times a second.

### What to keep in mind

- One application on one machine. The clients ran on the same machine as the server.
- The HTTP server of the Kotlin project is a few hundred lines written for this comparison. It is not representative of Ktor, faster or slower. Go's `net/http` does more.
- SQLite is compiled C in the Kotlin programs and Go translated from C in the other two.
- `native-image` compiles for x86-64-v3 by default, Go for the first x86-64 level.
- Kotlin/Native serves at most 960 connections at a time; the load used 16.
- GraalVM Community has no profile-guided optimisation. Oracle GraalVM would give another result.
- Resident memory is not the whole story for a container limit, but it is the same measure for all.
