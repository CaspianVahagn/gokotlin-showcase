# The same service with gokt and with Kotlin Multiplatform

[gokt-realworld](../gokt-realworld/) is Kotlin that gokt turns into Go source code. This directory holds the same service as an ordinary Kotlin Multiplatform project, built three ways: with Kotlin/Native, as a jar, and as a GraalVM native image of that jar. This report compares code, libraries and effort. Speed, sizes and build times are not in it yet; [Measurements](#measurements) says what will be measured and how.

Two things to know before reading the comparison:

- **The HTTP server is written by hand.** The Kotlin project does not use the server engine of Ktor, only its sockets. The reason is the acceptance test, see [HTTP](#http). A usual Kotlin service would use Ktor or a similar framework, have fewer lines than this one and answer malformed requests in its own way.
- **The acceptance test favours gokt.** Its answers were recorded from a Go program, and gokt-realworld uses the same Go libraries as that program. What it gets for free there (Go's texts for JSON and flag errors, the layout of Go's log lines, `net/http`'s reaction to broken requests) had to be written again here. About half of the code of this project exists for that reason and says nothing about Kotlin Multiplatform as such.

## Approach

One Gradle module with the targets `jvm` and `linuxX64`. The jar and the native image come from the same JVM classes. The handlers and queries were ported from gokt-realworld with the same names, the same SQL and the same order of checks.

| Source set | Content |
|---|---|
| `commonMain` | everything but the four points below |
| `jvmMain`, `linuxX64Main` | `main` and the program name, writing to stdout and stderr, SIGINT and SIGTERM, memory statistics for `/debug/vars` |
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

SQLite itself is not the same build: 3.50.1 as native C code here, 3.50.4 translated from C to Go in `modernc.org/sqlite`.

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

<!-- loc -->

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

<!-- native -->

<!-- graal -->

## Acceptance

`acceptance/run.sh` of gokt-realworld, unchanged: 27 cases with 1562 responses, plus logs, exit codes and database contents.

<!-- acceptance -->

The documented difference is `hostile/wrong-type-of-the-user`, the same as in gokt-realworld: for `{"user": 5}` the message names a Go type, an anonymous struct in the original. This project gives its classes the type names of gokt-realworld, so both programs send the same text.

The cases do not cover everything. A script also sent about 12,000 random connections, with broken JSON, paths, headers, chunks and tokens, to the jar and to gokt-realworld and compared the answers. It found several differences, which were fixed. These are known and remain:

- When a client goes away, gokt-realworld cancels its query. This project finishes it.
- gokt-realworld answers as soon as the first JSON value is complete or broken. This project reads the whole body first, so a client that stalls behind a complete value waits. With `Expect: 100-continue` and broken JSON, gokt-realworld may close the connection where this one keeps it.
- Bytes in a path that are neither escaped nor valid UTF-8 come back as U+FFFD in the `Location` of a redirect.

## Measurements

They follow after this report, on an idle machine and with all four programs in turns: `gokt-realworld`, `realworld-native`, `realworld-jvm`, `realworld-graal`. No number has been taken yet. The proposal:

| Point | How | To keep it fair |
|---|---|---|
| Size of the artifact | the file itself, stripped and not stripped; the jar with and without a Java runtime | the jar alone does not run; a `jlink` runtime is the honest comparison |
| Cold build | from sources with all downloads present but no build output, daemon or cache | downloads and toolchain unpacking apart; for gokt both steps, `gokt build` and `go build`, with an empty Go build cache; for the native image the jar build included |
| Build after a change in one file | change a string in one handler, build again | with and without a warm Gradle daemon; name what each tool can reuse |
| Memory and CPU of a build | peak memory and CPU time of the container's cgroup | same `--memory` and `--cpus` for all, in containers for all four |
| Start-up | from `exec` to the first answered request, many runs, and the memory at that moment | the page cache warm for all; the jar and the native image unpack their SQLite library at start, which counts |
| Throughput and latency | the load generator of gokt-realworld (`tools/loadgen`) with its three requests and the same database content | a warm-up for all, long enough for the JIT compiler of the JVM, and the curve during it shown apart; the same cores for each server, the generator on others |
| CPU and memory under load | CPU time per request and resident memory at a fixed rate that all four can hold, and at full load | no heap limit tuned for one program only; say which defaults hold (Go `GOGC`, the JVM's heap share, the Serial collector of GraalVM CE, the collector of Kotlin/Native) |
| Profiles | `pprof` for Go, `perf` for the two native programs, JFR or async-profiler for the jar | only to explain a difference, not to compare percentages between tools |

What to keep in mind when reading the numbers:

- SQLite is compiled C here and Go code translated from C there. Requests that spend their time in SQLite compare the two builds of SQLite more than the languages.
- The HTTP server here is a few hundred lines written for this comparison, against one that many people have tuned for years. It is not representative of Ktor, faster or slower.
- All four write one log line per request to stdout, unbuffered. It should go to the same place for all.
- GraalVM Community Edition has no profile-guided optimisation. Oracle GraalVM would give another result.
