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
| `jvmMain`, `linuxX64Main` | `main` and the program name, writing to stdout and stderr, SIGINT and SIGTERM, an environment variable, reading a text column, memory statistics for `/debug/vars`, the thread pool for waiting on sockets and the number of connections |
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

`Database.kt` adds what `database/sql` provides: transactions, parameters, a pool of connections (normally one) with one user at a time on each, and running a script of several statements, of which the driver executes only the first. It also builds the error texts of the Go driver, `constraint failed: UNIQUE constraint failed: articles.slug (2067)`, from the code and message of the exception.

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
| main, middleware, health, debug pages | 269 | 190 |
| User.kt | 131 | 109 |
| Profile.kt | 53 | 43 |
| Article.kt | 224 | 208 |
| Comment.kt | 78 | 68 |
| Tag.kt | 14 | 11 |
| auth (JWT) | 24 | 96 |
| queries | 304 | 204 |
| **subtotal, the application** | 1,097 | 929 |
| database access, driver errors |  | 149 |
| HTTP server, routing, URLs |  | 620 |
| JSON reading, errors, escapes |  | 296 |
| flags, log, durations, quoting |  | 227 |
| declarations of the platform parts |  | 13 |
| `jvmMain` |  | 37 |
| `linuxX64Main` with `signals.def` |  | 83 |
| **total** | 1,097 | 2,354 |

The code of the application itself is shorter here, mostly because rows are read with less text. The JWT part is longer, as the library is missing.

By source set, `commonMain` has 2,234 lines, `jvmMain` 37 and `linuxX64Main` 83. Counted apart:

| | gokt-realworld | realworld-kmp |
|---|---:|---:|
| build files | 49 | 106 |
| Docker files |  | 5 |
| scripts to build, test and clean | 11 | 58 |
| GraalVM options and metadata, recorded by a tool |  | 158 |

gokt-realworld also has 2,286 lines of generated Go in `gen/`. The unit tests here have 329 lines and cover only the parts written by hand; the tests of gokt-realworld were not ported.

## Third-party libraries

### gokt-realworld (`go.mod`)

| Module | Version | Licence | Why |
|---|---|---|---|
| github.com/CaspianVahagn/gokotlin/rt | v0.22.3-alpha | Apache-2.0 | runtime support of gokt |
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

**In short** (the reasons are in the [verdict](#verdict)):

- **Speed under full load:** with a database, the jar and Kotlin/Native lead level with one connection, and the jar alone with eight. Without a database, gokt is the fastest of the four.
- **gokt and the original Go program are equally fast**, within 7 % on every request with a database.
- **One shared connection is the weak spot of the Go programs.** With one connection gokt reaches a third to a half of the throughput of the jar and Kotlin/Native. With eight it is ahead of Kotlin/Native, except for the list of articles, where it has half.
- **Memory:** gokt needs 18 to 27 MB in every test, GraalVM up to 104, Kotlin/Native up to 184, the jar up to 508.
- **Builds:** after a change gokt needs 5.6 s, the jar 4.0 s, GraalVM 40 s and Kotlin/Native 50 s.

### What was measured

Taken in the night of 30 December 2026, in 50 minutes, on an AMD Ryzen 7 3700X (8 cores, 16 threads, 32 GB) with a desktop but no other work, Linux 7.3, with gokt 0.22.3-alpha, Go 1.27.2, Kotlin 2.5.0, Temurin 25.0.5 and GraalVM Community 25.0.2, by `scripts/bench-all.sh`. 16 clients without a pause run on four cores of their own. Every run is a new process with a warm-up (3 s, the jar 14 s) and 5 s of measurement, two runs per program in turns. The tables show medians, and the lowest and highest run where that helps.

| Column | Program |
|---|---|
| gokt | gokt-realworld |
| gokt-cgo | the same program with SQLite in C through cgo, `github.com/mattn/go-sqlite3` instead of `modernc.org/sqlite`; only for this measurement |
| native, jvm, graal | the three programs of this project |
| original | the Go program that gokt-realworld is a port of, only with the database in memory |

| Request | What it does |
|---|---|
| articles | list of 20 articles |
| article | one article, with a token |
| login | one query and a new token |
| write | a new article |
| refused | a token with a wrong signature, 401; no database |
| invalid | a valid token and an article without a title, 422: token, JSON input and validation; no database |
| health | the smallest answer of the service; no database |

All programs give the same answers to these requests, apart from tokens, times and the version data of `/health`; the script checks this first, with one and with eight connections.

### What is the same for all

- **SQL.** The statements are the same text, in one transaction per request, and every statement is prepared anew. The original has the same queries, but reads without a transaction around them.
- **SQLite settings.** With `REALWORLD_CONNECTIONS=N`, N connections to a database file on a tmpfs: WAL, `foreign_keys=ON`, `synchronous=NORMAL`, `busy_timeout=5000`, `cache_size=-2000`, `mmap_size=0`, set on every connection. A free connection is reused in the same order, the one used last first. Without the variable there is one connection to a database in memory, the default of all programs.
- **Processor.** Go is compiled with `GOAMD64=v3`, Kotlin/Native with `x86-64-v3` as target CPU, and `native-image` compiles for x86-64-v3 by default. The JVM compiles for the machine that it runs on.

| SQLite | gokt, original | gokt-cgo | native, jvm, graal |
|---|---|---|---|
| comes from | `modernc.org/sqlite` 1.40.1 | `mattn/go-sqlite3` 1.14.32 | `androidx.sqlite:sqlite-bundled` 2.7.1 |
| version | 3.50.4 | 3.50.4 | 3.50.1 |
| compiled | C translated to Go, by Go for v3 | by GCC 12.2, `-O2`, first x86-64 level | by Clang 19.1, first x86-64 level |
| threads | serialized | serialized | serialized |
| memory statistics | off | off | off |
| page cache | one for all connections, behind one lock | one per connection | one per connection |
| shared cache, progress callback | compiled in | left out | left out |
| `secure_delete` | off | on | on |

The options of gokt-cgo are set to those of androidx; the defaults of `go-sqlite3` differ. go-sqlite3 has no release with SQLite 3.50.1; 3.50.4 is the version of the translated library, so gokt and gokt-cgo have the same SQLite source and differ in its compilation, the options in the table and the driver.

### What could not be made the same

- **The HTTP server.** gokt-realworld and the original use Go's `net/http`. This project has a few hundred lines written for this comparison, which do less, and are not representative of Ktor. The requests without a database show the difference of everything but SQLite; they do not separate the server from JSON, tokens and the log line.
- **The way an error is answered.** refused and invalid throw an exception in gokt-realworld (a Go panic) and in this project; the original returns.
- **SQLite in the Kotlin programs** is a finished library for the first x86-64 level, also in the program that is otherwise compiled for v3.
- **The page cache of the translated SQLite** is compiled with `ENABLE_MEMORY_MANAGEMENT`, so its connections share one cache and one lock. This concerns gokt with eight connections, and not gokt-cgo.
- **Times.** The Go drivers turn a time column into a `time.Time` and the handlers format it; this project reads the text and rewrites it.
- **A client that goes away** cancels its query in the Go programs. To make that possible, `modernc.org/sqlite` starts a goroutine for every statement and go-sqlite3 one for every row, so part of the difference between gokt and gokt-cgo comes from the drivers and not from SQLite. This project does not cancel queries.
- **Writing with several connections** was not measured. SQLite has one writer at a time, whatever the number of connections.
- GraalVM Community has no profile-guided optimisation. Oracle GraalVM would give another result.

### Size

Of the programs as they are published, with the defaults of each toolchain.

| | gokt | Kotlin/Native | jar | GraalVM |
|---|---:|---:|---:|---:|
| program, MB | 18.2 | 7.3 | 7.9 | 28.2 |
| without symbols, MB | 11.9 | 5.6 | | 28.2 |
| with what it needs to run, MB | 18.2 | 7.3 | 51 | 28.2 |

The 51 MB are the jar and a runtime made with `jlink` from the four modules that it uses. A complete JDK is several times larger. The native programs need the C library of the system, the gokt program needs nothing.

### Start

| | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| until the first answer, ms | 7.9 | 6.4 | 13.6 | 283.7 | 9.3 | 6.7 |
| CPU time, ms | 0 | 0 | 10 | 580 | 0 | 0 |
| memory, MB | 14 | 15 | 28 | 101 | 25 | 14 |
| stop after SIGTERM, ms | 2 | 2 | 105 | 10 | 3 | 2 |

```mermaid
---
config:
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Start until the first answer"
    x-axis ["gokt", "gokt, SQLite in C", "Kotlin/Native", "jar", "GraalVM", "original"]
    y-axis "ms" 0 --> 300
    bar [7.9, 6.4, 13.6, 283.7, 9.3, 6.7]
```

### Reading with one and with eight connections

Eight threads for the server. Requests per second:

| | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| articles, in memory | 1,128 | 1,215 | 2,974 | 2,861 | 2,249 | 1,219 |
| articles, file, 1 connection | 1,279 | 1,211 | 2,965 | 2,816 | 2,214 | |
| articles, file, 8 connections | 4,610 | 7,278 | 9,138 | 20,025 | 15,129 | |
| article, in memory | 3,755 | 4,175 | 12,135 | 11,665 | 9,047 | 3,654 |
| article, file, 1 connection | 3,622 | 3,970 | 11,382 | 11,066 | 8,730 | |
| article, file, 8 connections | 17,260 | 29,211 | 15,574 | 37,910 | 27,350 | |
| login, in memory | 7,504 | 8,003 | 16,803 | 19,724 | 13,987 | 7,448 |
| login, file, 1 connection | 6,964 | 7,427 | 16,271 | 17,968 | 13,245 | |
| login, file, 8 connections | 38,793 | 51,606 | 17,582 | 53,712 | 36,888 | |

The database in a file: the light bar is the throughput with eight connections, the dark bar in front of it the one with a single connection.

```mermaid
---
config:
  themeVariables:
    xyChart:
      plotColorPalette: "#A9CDEE, #2F6DB0"
---
xychart-beta
    title "One article"
    x-axis ["gokt", "gokt, SQLite in C", "Kotlin/Native", "jar", "GraalVM"]
    y-axis "requests per second" 0 --> 40000
    bar [17260, 29211, 15574, 37910, 27350]
    bar [3622, 3970, 11382, 11066, 8730]
```

```mermaid
---
config:
  themeVariables:
    xyChart:
      plotColorPalette: "#A9CDEE, #2F6DB0"
---
xychart-beta
    title "List of 20 articles"
    x-axis ["gokt", "gokt, SQLite in C", "Kotlin/Native", "jar", "GraalVM"]
    y-axis "requests per second" 0 --> 22000
    bar [4610, 7278, 9138, 20025, 15129]
    bar [1279, 1211, 2965, 2816, 2214]
```

```mermaid
---
config:
  themeVariables:
    xyChart:
      plotColorPalette: "#A9CDEE, #2F6DB0"
---
xychart-beta
    title "Login"
    x-axis ["gokt", "gokt, SQLite in C", "Kotlin/Native", "jar", "GraalVM"]
    y-axis "requests per second" 0 --> 60000
    bar [38793, 51606, 17582, 53712, 36888]
    bar [6964, 7427, 16271, 17968, 13245]
```

Latency (median / 99th percentile), CPU time per request with the number of cores in use, and memory (mean / highest), all with the database in a file:

| | gokt | gokt-cgo | native | jvm | graal |
|---|---:|---:|---:|---:|---:|
| articles, 1 connection: ms | 9.0 / 53.5 | 9.3 / 55.7 | 5.2 / 7.2 | 5.8 / 5.9 | 7.3 / 9.0 |
| articles, 1 connection: CPU µs (cores) | 1,058 (1.4) | 1,248 (1.5) | 882 (2.6) | 599 (1.7) | 762 (1.7) |
| articles, 1 connection: MB | 22 / 22 | 24 / 24 | 94 / 109 | 444 / 444 | 54 / 74 |
| article, 1 connection: ms | 3.1 / 19.2 | 2.9 / 17.7 | 1.2 / 2.8 | 1.4 / 1.7 | 1.7 / 3.1 |
| article, 1 connection: CPU µs (cores) | 401 (1.4) | 408 (1.6) | 321 (3.6) | 259 (2.9) | 340 (3.0) |
| article, 1 connection: MB | 23 / 24 | 23 / 24 | 122 / 140 | 464 / 464 | 33 / 74 |
| login, 1 connection: ms | 1.7 / 9.6 | 1.6 / 8.9 | 0.7 / 2.6 | 0.9 / 1.1 | 1.1 / 2.0 |
| login, 1 connection: CPU µs (cores) | 222 (1.6) | 230 (1.7) | 253 (4.1) | 175 (3.1) | 198 (2.6) |
| login, 1 connection: MB | 23 / 23 | 23 / 24 | 116 / 133 | 462 / 462 | 31 / 74 |
| articles, 8 connections: ms | 3.1 / 8.8 | 2.1 / 4.6 | 1.4 / 5.5 | 0.7 / 1.8 | 0.9 / 3.0 |
| articles, 8 connections: CPU µs (cores) | 789 (3.6) | 837 (6.1) | 568 (5.2) | 331 (6.6) | 430 (6.5) |
| articles, 8 connections: MB | 24 / 26 | 24 / 26 | 135 / 142 | 465 / 465 | 57 / 77 |
| article, 8 connections: ms | 0.9 / 2.2 | 0.5 / 1.5 | 0.7 / 3.1 | 0.4 / 1.0 | 0.5 / 2.5 |
| article, 8 connections: CPU µs (cores) | 287 (5.0) | 232 (6.8) | 298 (4.6) | 165 (6.3) | 225 (6.2) |
| article, 8 connections: MB | 23 / 24 | 24 / 26 | 139 / 144 | 465 / 465 | 79 / 104 |
| login, 8 connections: ms | 0.3 / 1.1 | 0.3 / 1.0 | 0.6 / 2.9 | 0.3 / 0.7 | 0.4 / 1.6 |
| login, 8 connections: CPU µs (cores) | 141 (5.5) | 126 (6.5) | 251 (4.4) | 106 (5.7) | 157 (5.8) |
| login, 8 connections: MB | 23 / 24 | 24 / 24 | 121 / 135 | 471 / 471 | 55 / 86 |

- **With one connection, the Kotlin programs answer 1.7 to 3.1 times as many requests as gokt.** gokt keeps only 1.4 to 1.6 of its eight threads busy. The original Go program is as slow, and gokt answers *more* requests on one thread than on eight (articles in memory: 2,138 against 1,128). So the time is lost in handing the one connection from one waiting request to the next, which Go does by waking a goroutine on another thread. It is not the generated code.
- **With eight connections gokt is 3.6 to 5.6 times faster than with one**, the jar 3.0 to 7.1 times. Kotlin/Native gains much less, except for the list of articles.
- **SQLite in C** gives gokt another 33 to 69 % with eight connections, and 5 % less to 10 % more with one. The table "What is the same for all" names what else differs between the two (page cache, driver).

### Writing

New articles, in memory, one connection, eight threads:

| | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| requests per second | 1,410 | 2,354 | 3,594 | 3,647 | 3,141 | 1,406 |
| latency p50 / p99, ms | 8.0 / 49.6 | 4.9 / 29.5 | 4.3 / 6.4 | 4.5 / 4.7 | 5.1 / 7.5 | 8.0 / 50.3 |
| CPU µs per request (cores) | 932 (1.3) | 674 (1.6) | 733 (2.6) | 544 (2.0) | 683 (2.1) | 948 (1.3) |
| memory mean / highest, MB | 25 / 27 | 26 / 28 | 110 / 123 | 465 / 467 | 58 / 76 | 26 / 28 |

SQLite matters most here: with SQLite in C the same program writes 67 % more. gokt and the original are equal.

### Without the database

| Requests per second | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| refused, 8 threads | 80,652 | 80,686 | 17,880 | 64,745 | 43,769 | 101,597 |
| invalid, 8 threads | 77,986 | 78,154 | 15,933 | 61,117 | 40,487 | 91,338 |
| health, 8 threads | 139,169 | 139,342 | 24,645 | 81,058 | 51,903 | 137,784 |
| refused, 1 thread | 22,692 | 22,235 | 6,015 | 18,633 | 10,553 | 29,440 |
| invalid, 1 thread | 22,238 | 21,726 | 5,759 | 17,505 | 9,385 | 26,490 |
| health, 1 thread | 43,482 | 43,448 | 9,078 | 24,955 | 15,549 | 42,505 |

```mermaid
---
config:
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Refused token, no database, 8 threads"
    x-axis ["gokt", "gokt, SQLite in C", "Kotlin/Native", "jar", "GraalVM", "original"]
    y-axis "requests per second" 0 --> 110000
    bar [80652, 80686, 17880, 64745, 43769, 101597]
```

CPU time per request in microseconds, with the cores in use:

| | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| refused, 8 threads | 76 (6.1) | 76 (6.1) | 251 (4.5) | 81 (5.2) | 126 (5.5) | 58 (5.9) |
| invalid, 8 threads | 78 (6.1) | 78 (6.1) | 263 (4.2) | 88 (5.3) | 139 (5.6) | 66 (6.0) |
| health, 8 threads | 38 (5.3) | 38 (5.3) | 168 (4.2) | 59 (4.8) | 96 (5.0) | 39 (5.3) |
| refused, 1 thread | 38 (0.9) | 39 (0.9) | 158 (0.9) | 47 (0.9) | 88 (0.9) | 29 (0.8) |
| invalid, 1 thread | 39 (0.9) | 40 (0.9) | 166 (1.0) | 50 (0.9) | 100 (0.9) | 32 (0.9) |
| health, 1 thread | 18 (0.8) | 18 (0.8) | 103 (0.9) | 34 (0.8) | 57 (0.9) | 18 (0.8) |

- gokt is ahead of all three Kotlin programs, by 22 to 74 % over the jar and with 3.8 to 5.7 times the throughput of Kotlin/Native. The servers differ (`net/http` against code written for this comparison), so this is no statement about the compilers alone.
- `health` is as fast as in the original. `refused` and `invalid` reach 77 to 85 % of the original, which answers them without an exception; in gokt they are a Go panic that is caught.

### The same on one core

| Requests per second | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| articles, in memory | 2,138 | 2,360 | 2,327 | 5,160 | 3,475 | 2,218 |
| articles, file, 1 connection | 2,361 | 2,344 | 2,319 | 5,070 | 3,388 | |
| articles, file, 8 connections | 2,366 | 2,343 | 2,698 | 5,008 | 3,404 | |
| article, in memory | 6,339 | 7,313 | 4,027 | 9,960 | 6,602 | 6,338 |
| article, file, 1 connection | 6,067 | 7,009 | 4,000 | 9,553 | 5,824 | |
| article, file, 8 connections | 6,078 | 6,884 | 4,960 | 9,641 | 6,372 | |
| login, in memory | 12,234 | 12,881 | 5,834 | 15,413 | 8,699 | 12,552 |
| login, file, 1 connection | 11,359 | 12,204 | 5,503 | 14,990 | 9,190 | |
| login, file, 8 connections | 11,558 | 12,211 | 6,126 | 14,782 | 9,263 | |

### CPU and memory at 500 requests per second

One article, in memory, eight threads. All programs keep up:

| | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| latency p50 / p99, ms | 0.4 / 0.5 | 0.4 / 0.5 | 0.4 / 0.5 | 0.3 / 0.4 | 0.4 / 0.5 | 0.4 / 0.5 |
| CPU µs per request (cores) | 468 (0.2) | 450 (0.2) | 388 (0.2) | 434 (0.2) | 446 (0.2) | 450 (0.2) |
| memory mean / highest, MB | 22 / 23 | 21 / 23 | 41 / 49 | 356 / 358 | 73 / 73 | 21 / 21 |

At an everyday load nobody notices a difference in speed. What remains is memory.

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

```mermaid
---
config:
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Build after a change, daemon warm"
    x-axis ["gokt", "Kotlin/Native", "jar", "GraalVM"]
    y-axis "seconds" 0 --> 60
    bar [5.6, 49.5, 4.0, 40.1]
```

- The cold build of gokt compiles Go's standard library and SQLite too; Go keeps both in its cache afterwards.
- `native-image` always runs in full: the script calls it directly, without a check for changes.
- The start-up cache of the gokt compiler (made once by `gokt setup`, about 15 s) counts as part of the installation, like the Kotlin/Native toolchain.
- Memory is what the processes of the build use, without the page cache, measured five times a second.

### Memory under load

Mean resident memory while the programs answer one article per request, eight threads, eight connections:

```mermaid
---
config:
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Memory under load"
    x-axis ["gokt", "gokt, SQLite in C", "Kotlin/Native", "jar", "GraalVM"]
    y-axis "MB" 0 --> 500
    bar [23, 24, 139, 465, 79]
```

### What to keep in mind

- One application on one machine. The clients ran on the same machine as the server, on cores of their own. They never used more than 4.9 of their 8 threads.
- Kotlin/Native serves at most 960 connections of clients at a time; the load used 16.
- Resident memory is not the whole story for a container limit, but it is the same measure for all. The jar takes what the machine offers: its heap may grow to a quarter of the 32 GB.

### Verdict

**No program wins everywhere. For this service gokt is the best of the four if low memory and a quick start count and builds should stay short, and the jar is the best if the highest throughput on a database counts.**

### Strengths at a glance

```mermaid
---
config:
  radar:
    width: 560
    height: 560
    marginLeft: 150
    marginRight: 260
    marginTop: 80
    axisLabelFactor: 1.08
    curveTension: 0
  themeVariables:
    cScale0: "#D55E00"
    cScale1: "#7B3FA0"
    cScale2: "#0072B2"
    cScale3: "#009E73"
    radar:
      curveOpacity: 0.08
      curveStrokeWidth: 3
---
radar-beta
    title Strengths of the four programs (100 = best of the four)
    axis db8["Database, 8 connections"]
    axis db1["Database, 1 connection"]
    axis nodb["No database"]
    axis cpu["Little CPU time"]
    axis mem["Little memory"]
    axis start["Quick start"]
    axis build["Quick build"]
    axis size["Small program"]
    curve gokt["gokt"]{42, 39, 100, 57, 100, 100, 71, 40}
    curve native["Kotlin/Native"]{39, 99, 20, 51, 18, 58, 8, 100}
    curve jvm["jar"]{100, 100, 72, 100, 5, 3, 100, 14}
    curve graal["GraalVM"]{72, 77, 47, 73, 37, 85, 10, 26}
    max 100
    min 0
    ticks 5
    graticule polygon
```

The best of the four gets 100 points in each discipline, the others their share of it: 50 points mean half the throughput, or twice the time, memory or size. Several requests are combined with the geometric mean. All speeds are with eight threads.

| Points | gokt | Kotlin/Native | jar | GraalVM | Measured as |
|---|---:|---:|---:|---:|---|
| Database, 8 connections | 42 | 39 | **100** | 72 | requests per second, file, 8 connections: articles, article, login |
| Database, 1 connection | 39 | 99 | **100** | 77 | the same with 1 connection |
| No database | **100** | 20 | 72 | 47 | requests per second: refused, invalid, health |
| Little CPU time | 57 | 51 | **100** | 73 | CPU time per request with a database, 8 connections |
| Little memory | **100** | 18 | 5 | 37 | mean memory with a database, 8 connections |
| Quick start | **100** | 58 | 3 | 85 | time until the first answer |
| Quick build | 71 | 8 | **100** | 10 | build after a change, daemon warm |
| Small program | 40 | **100** | 14 | 26 | what is needed to run it; the jar with its runtime |

The area of a shape is no overall score. It depends on the order of the axes, and how much a discipline counts depends on the service. The variant of gokt with SQLite in C is left out; with eight connections it reaches 65 points with a database instead of 42.

### Which one to take

| If this matters most | Take | Why |
|---|---|---|
| highest throughput with a database | the jar | 1.4 to 4.3 times gokt with eight connections, 2.2 to 3.1 times with one, where Kotlin/Native is level with it |
| throughput without a database | gokt | 1.3 to 1.7 times the jar, 1.8 to 2.7 times GraalVM, 4.5 to 5.7 times Kotlin/Native (eight threads) |
| memory | gokt | 18 to 25 MB on average under load; GraalVM 31 to 79, Kotlin/Native 94 to 177, the jar 247 to 508 |
| start | gokt or GraalVM | 8 and 9 ms; Kotlin/Native 14, the jar 284 |
| smallest file | Kotlin/Native | 7.3 MB; gokt 18.2, or 11.9 without symbols |
| short builds after a change | the jar or gokt | 4.0 and 5.6 s; the other two 40 s and more |

**What this says about gokt**

- **The translation costs little.** Against the Go program that it is a port of, gokt-realworld is between 7 % slower and 3 % faster on every request with a database. Only answers that are an exception in Kotlin and a plain `return` in Go cost more, 15 to 23 % of the throughput.
- **Its limits here are those of Go's libraries**: one connection shared by many goroutines, and SQLite translated from C. A gokt service with SQLite should open several connections for reading. That alone is worth a factor of 3.6 to 5.6, more than any other choice in this report.
- **SQLite in C is worth a look if the database is the bottleneck**: 33 to 69 % more with eight connections, 67 % more when writing. The price is a C compiler for the build and a program that depends on the C library.

**What this says about the others**

- **The jar** has the best compiler for long-running code, and it shows in the CPU time: with a database it needs the least per request at full load. It pays with memory and start-up time.
- **GraalVM** is the middle: it starts like gokt, reaches 69 to 76 % of the jar with eight connections and needs a sixth to a ninth of its memory. Every change costs almost a complete build.
- **Kotlin/Native** does well with one connection and stays behind with several. On requests without a database it is the slowest by far. Part of that is the server of this comparison and `select()` on its sockets, so it should not be read as a judgement on Kotlin/Native in general.

**How far this carries:** one small service, one machine, two runs of 5 s per value, an HTTP server on the Kotlin side that nobody uses elsewhere, and three builds of SQLite. Differences below about 10 % say nothing. The factors of two and more, the memory and the build times are solid for this service.
