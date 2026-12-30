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

<!-- The tables with "…" are filled from `tables.md` of `scripts/bench-all.sh`; the summary and the verdict follow from them. -->

**In short:** …

### What was measured

Taken on … on an idle AMD Ryzen 7 3700X (8 cores, 16 threads, 32 GB), Linux 7.3, with gokt 0.22.3-alpha, Go 1.27.2, Kotlin 2.5.0, Temurin 25.0.x and GraalVM Community 25.0.2, by `scripts/bench-all.sh`. 16 clients without a pause run on four cores of their own. Every run is a new process with a warm-up (3 s, the jar 14 s) and 5 s of measurement, two runs per program in turns. The tables show medians, and the lowest and highest run where that helps.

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
| until the first answer, ms | … | … | … | … | … | … |
| CPU time, ms | … | … | … | … | … | … |
| memory, MB | … | … | … | … | … | … |
| stop after SIGTERM, ms | … | … | … | … | … | … |

### Reading with one and with eight connections

Eight threads for the server. Requests per second:

| | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| articles, in memory | … | … | … | … | … | … |
| articles, file, 1 connection | … | … | … | … | … | |
| articles, file, 8 connections | … | … | … | … | … | |
| article, in memory | … | … | … | … | … | … |
| article, file, 1 connection | … | … | … | … | … | |
| article, file, 8 connections | … | … | … | … | … | |
| login, in memory | … | … | … | … | … | … |
| login, file, 1 connection | … | … | … | … | … | |
| login, file, 8 connections | … | … | … | … | … | |

Latency, CPU time per request and memory: …

### Writing

New articles, in memory, one connection, eight threads: …

### Without the database

| Requests per second | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| refused, 8 threads | … | … | … | … | … | … |
| invalid, 8 threads | … | … | … | … | … | … |
| health, 8 threads | … | … | … | … | … | … |
| refused, 1 thread | … | … | … | … | … | … |
| invalid, 1 thread | … | … | … | … | … | … |
| health, 1 thread | … | … | … | … | … | … |

Where the clients were the limit, the CPU time per request says more: …

### The same on one core

| Requests per second | gokt | gokt-cgo | native | jvm | graal | original |
|---|---:|---:|---:|---:|---:|---:|
| articles, in memory | … | … | … | … | … | … |
| articles, file, 1 connection | … | … | … | … | … | |
| articles, file, 8 connections | … | … | … | … | … | |
| article, in memory | … | … | … | … | … | … |
| article, file, 1 connection | … | … | … | … | … | |
| article, file, 8 connections | … | … | … | … | … | |
| login, in memory | … | … | … | … | … | … |
| login, file, 1 connection | … | … | … | … | … | |
| login, file, 8 connections | … | … | … | … | … | |

### CPU and memory at 500 requests per second

One article, in memory, eight threads: …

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
- Kotlin/Native serves at most 960 connections of clients at a time; the load used 16.
- Resident memory is not the whole story for a container limit, but it is the same measure for all. The jar takes what the machine offers: its heap may grow to a quarter of the 32 GB.

### Verdict

…
