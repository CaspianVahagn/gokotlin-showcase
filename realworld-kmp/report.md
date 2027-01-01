# The same service with gokt and with Kotlin Multiplatform

[gokt-realworld](../gokt-realworld/) is Kotlin that gokt turns into Go source code. This directory holds the same service as an ordinary Kotlin Multiplatform project, built with Kotlin/Native, as a jar and as a GraalVM native image, and each of the three also as a version on a Ktor server. This report compares speed, memory, builds, code and libraries.

## In short

**No program wins everywhere. For this service gokt is the best choice if low memory, a quick start and short builds count, and the jar if the highest throughput on a database counts.**

- **Speed with a database:** the jar is the fastest with eight connections, at 1.4 to 4.2 times the requests of the port. With one connection the Kotlin programs are ahead of the port too, by a factor of 1.9 to 2.8 for the jar.
- **[Tuning the gokt service](#the-tuned-version-of-gokt) closes much of that gap.** Three small changes to its code make it 1.8 to 3.0 times as fast with one connection and 1.3 to 1.9 times with eight. It then almost keeps up with the jar on a login with eight connections, and stays far behind on the list of articles.
- **[Tuning the jar](#settings-alone) saves memory and start-up time, but does not make it faster.** Three options and a start-up cache bring it from 454 to 156 MB and from 270 to 90 ms until the first answer, for 2 to 6 % of the throughput. gokt tuned still needs only 38 MB.
- **Speed without a database:** gokt is the fastest, 1.3 to 1.8 times the jar and 4.6 to 5.7 times Kotlin/Native.
- **The translation costs little.** The port is as fast as the Go program that it was ported from, within 6 % on every request with a database.
- **Memory under load:** gokt 22 to 27 MB, tuned 35 to 42, GraalVM 32 to 88 and with Ktor 76 to 118, Kotlin/Native 86 to 134 and with Ktor 157 to 351, the jars 399 to 496, tuned 131 to 213 (means, eight threads).
- **Builds after a change:** the jar 4.1 s, gokt 5.7 s, GraalVM 40 s, Kotlin/Native 50 s. With Ktor: the jar 5.9 s, Kotlin/Native 75 s, GraalVM 62 s.

### The candidates

All of them are the same service, written in Kotlin. They differ in what the compiler makes of it.

**gokt** (the port) turns the Kotlin code into Go source code, and the Go toolchain compiles that to one program.
- *Good:* small memory, a start in milliseconds, quick builds, one file that needs nothing else, and all Go libraries.
- *Price:* Go libraries instead of the Kotlin and Java ones, and gokt is still an alpha version. Go compiles ahead of time and cannot optimise further while the program runs.

**gokt tuned** is the same service, changed in three places. "Tuned" means here: a queue in front of each database connection, no extra work for cancelling queries, and a garbage collector that runs less often. The answers and the SQL are the same, and gokt itself is not changed. Details are in [The tuned version of gokt](#the-tuned-version-of-gokt), the code of every change in [changes.md](gokt-tuned/changes.md).
- *Good:* 1.3 to 3.0 times the throughput of the port when reading from a database file, depending on the request.
- *Price:* about 12 MB more memory and one more file of code. With many edits at once, single ones can [fail after 5 s](#edits-with-eight-connections).

**Jar** is Kotlin in its usual form: bytecode that a Java runtime executes. The runtime watches the program and compiles the busy parts to machine code while it runs.
- *Good:* the highest throughput with a database, quick builds, and every Java library.
- *Price:* a Java runtime on the target machine, a start of about 0.3 s, a warm-up until it is fast, and the most memory.

**Jar tuned** is the same jar, not a line changed, started with other options: a heap of at most 64 MB (`-Xmx64m`), the parallel garbage collector, shorter object headers, and an AOT cache. That is a file in which Java keeps what it learned in a training run (loaded classes and which code is busy), so that it need not start from nothing. It is the counterpart of the garbage collector setting in gokt tuned: without it one would compare a Go program told to be frugal with a Java program told to take what it likes.
- *Good:* about a third of the memory and of the start time, for a few percent of the throughput.
- *Price:* the limit has to fit the service: too small, and the program slows down or fails with an `OutOfMemoryError`. The cache is 28 MB more to ship, is made by a run with requests, and fits only this jar and this Java.

**GraalVM** compiles that jar ahead of time to a native program with `native-image`.
- *Good:* starts almost like gokt and needs far less memory than the jar.
- *Price:* `native-image` must know at build time what the program will use. What is looked up only at run time (reflection, calls from C libraries, resource files) has to be listed in `reachability-metadata.json`. If an entry is missing, the build still succeeds and the program fails when it gets there. Here the file has 157 lines, recorded by a tool while the jar was running, and it has to be checked again after each new library. Each build takes about 40 s.

**Kotlin/Native** compiles Kotlin through LLVM straight to machine code, without Java.
- *Good:* the smallest program, a quick start, and direct calls to C libraries.
- *Price:* a toolchain of its own (compiler, LLVM and system headers) that is downloaded first, the slowest builds after a change, and only libraries that are published for Kotlin/Native. Things that Java or Go bring along may be missing: here signals needed 20 lines of C.

**With Ktor** means the jar, the GraalVM or the Kotlin/Native program on a common server framework instead of the HTTP server written for this comparison. It shows the usual way, with little more than a third of the code for that part. The jar and GraalVM use Ktor's Netty engine, Kotlin/Native uses CIO. For GraalVM the metadata grows from 157 to 1,070 lines, all recorded by the tool, see [the version with Ktor](#the-version-with-ktor).

### Why tuned versions are a bit more fair

The defaults of the platforms are far apart, and the untuned programs are measured with them:

| | gokt | gokt tuned | jar | jar tuned | GraalVM, Kotlin/Native |
|---|---|---|---|---|---|
| when the garbage collector starts | from a heap of 4 MB | from 16 MB | the heap begins at about 500 MB on this machine and may grow to 8 GB | the heap may grow to 64 MB | GraalVM: the heap may grow to 80 % of the memory; Kotlin/Native decides by memory pressure and a timer |
| changes to the code | none | database access | none | none | none |

- **Memory:** Java takes much memory first and cleans up rarely. Go keeps the heap small and cleans up all the time. `GOGC=400` moves Go one step towards Java, and `-Xmx64m` moves Java several steps towards Go. The tuned programs meet closer to the middle, although Java still needs about four times as much.
- **Cancelling:** `database/sql` starts goroutines to be able to cancel a transaction. The Kotlin programs do nothing like it, and gokt tuned leaves it out too.
- **The queue is different.** It makes up for no default, it is a real optimisation of how the connection is shared. The Kotlin programs did not get anything like it, so the comparison with gokt tuned is not entirely even.

So there are three levels to compare:

| Level | gokt | jar | Requests per second, 8 connections: articles / article / login | Memory, MB |
|---|---|---|---|---|
| defaults | gokt | jar | 4,654 / 16,848 / 37,363 against 19,738 / 37,395 / 53,285 | 25 against 454 |
| settings only | gokt with `GOGC=400` | jar tuned | 5,065 / 17,288 / 39,272 against 19,329 / 35,275 / 52,231 | 38 against 156 |
| settings and code | gokt tuned | nobody tried | 5,934 / 31,382 / 50,698 | 38 |

### Which one to take

| If this matters most | Take | Why |
|---|---|---|
| highest throughput with a database | the jar | with eight connections 1.4 to 4.2 times the port and 1.1 to 3.3 times gokt tuned |
| throughput without a database | gokt | 1.3 to 1.8 times the jar, 1.9 to 2.7 times GraalVM, 4.6 to 5.7 times Kotlin/Native (eight threads) |
| memory | gokt | 25 MB with eight connections, 38 tuned; the next one, GraalVM, needs 32 to 88, the tuned jar 131 to 168 |
| start | gokt or GraalVM | 7 and 9 ms; Kotlin/Native 13, the jar 270, tuned 90, with Ktor 780 |
| smallest file | Kotlin/Native | 7.3 MB; gokt 17.7, or 11.9 without symbols |
| short builds after a change | the jar or gokt | 4.1 and 5.7 s; GraalVM and Kotlin/Native 40 s and more |
| the least code to write in ordinary Kotlin | the jar with Ktor | 571 lines instead of about 1,545, see [the version with Ktor](#the-version-with-ktor) |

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
    cScale1: "#E6A700"
    cScale2: "#7B3FA0"
    cScale3: "#0072B2"
    cScale4: "#56B4E9"
    cScale5: "#009E73"
    radar:
      curveOpacity: 0.06
      curveStrokeWidth: 3
---
radar-beta
    title Strengths (100 = best of the nine programs)
    axis db8["Database, 8 connections"]
    axis db1["Database, 1 connection"]
    axis write["Writing"]
    axis nodb["No database"]
    axis cpu["Little CPU time"]
    axis mem["Little memory"]
    axis start["Quick start"]
    axis build["Quick build"]
    axis size["Small program"]
    curve gokt["gokt"]{42, 35, 28, 100, 59, 100, 100, 71, 41}
    curve gokttuned["gokt tuned"]{62, 79, 51, 100, 70, 65, 100, 71, 41}
    curve native["Kotlin/Native"]{40, 81, 64, 20, 51, 19, 55, 8, 100}
    curve jvm["jar"]{100, 82, 63, 70, 98, 5, 3, 100, 14}
    curve jvmtuned["jar tuned"]{97, 82, 62, 70, 95, 16, 8, 100, 9}
    curve graal["GraalVM"]{73, 63, 54, 47, 71, 37, 76, 10, 26}
    max 100
    min 0
    ticks 5
    graticule polygon
```

The best of the nine programs gets 100 points in each discipline, the others their share of it: 50 points mean half the throughput, or twice the time, memory or size. Several requests are combined with the geometric mean. All speeds are with eight threads. The three Ktor programs are only in the table, to keep the picture readable.

| Points | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar tuned | jar, Ktor | GraalVM | GraalVM, Ktor | Measured as |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| Database, 8 connections | 42 | 62 | 40 | 33 | **100** | 97 | 86 | 73 | 55 | requests per second, file, 8 connections: articles, article, login |
| Database, 1 connection | 35 | 79 | 81 | 74 | 82 | 82 | **100** | 63 | 79 | the same with 1 connection |
| Writing | 28 | 51 | 64 | **100** | 63 | 62 | 80 | 54 | 68 | requests per second: write, in memory |
| No database | **100** | **100** | 20 | 15 | 70 | 70 | 60 | 47 | 32 | requests per second: refused, invalid, health |
| Little CPU time | 59 | 70 | 51 | 37 | 98 | 95 | **100** | 71 | 61 | CPU time per request with a database, 8 connections |
| Little memory | **100** | 65 | 19 | 8 | 5 | 16 | 6 | 37 | 24 | mean memory with a database, 8 connections |
| Quick start | **100** | **100** | 55 | 42 | 3 | 8 | 1 | 76 | 32 | time until the first answer |
| Quick build | 71 | 71 | 8 | 5 | **100** | **100** | 69 | 10 | 7 | build after a change, daemon warm |
| Small program | 41 | 41 | **100** | 75 | 14 | 9 |  | 26 | 14 | what is needed to run it; the jar with its runtime |

The area of a shape is no overall score. It depends on the order of the axes, and how much a discipline counts depends on the service. An empty cell was not measured. Start, build, size and the requests without a database are those of the port for gokt tuned as well, and build and the requests without a database those of the jar for the tuned jar. The size of the tuned jar includes its AOT cache.

### How far this carries

- One small service on one machine, with two runs of 5 s per value. Differences below about 10 % say nothing. Factors of two and more, memory and build times are solid for this service.
- **Only gokt got a tuning round in its code.** The port and the jar are the fair pair for "written once, not optimised", and both have a version with other settings. gokt tuned shows what the platform can give, and nobody has looked for the same in the code of the Kotlin programs, see [why tuned versions are a bit more fair](#why-tuned-versions-are-a-bit-more-fair).
- **The HTTP server of the Kotlin programs without Ktor is written by hand** and used nowhere else, see [HTTP](#http). The three Ktor programs show the usual way.
- **The acceptance test favours gokt.** Its answers were recorded from a Go program, and gokt-realworld uses the same Go libraries as that program. More than half of the lines of the Kotlin project stand in for Go's standard library. They say nothing about Kotlin Multiplatform as such.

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

Go has a goroutine per connection and blocking calls. Here it is a coroutine per connection and suspending calls, so `Handler` is a `suspend` function type. SQLite calls block their thread in both. A client that goes away gives up its place in gokt-realworld while its request waits for a connection, through the request's context. A query that has begun runs to its end in both.

### Errors

Both throw an `ApiException` and turn it into a response in one place, `guarded`. In Go that throw is a panic, and an exception must not leave a function that Go calls. Here an exception may cross every layer, and the only rule is to let `CancellationException` pass.

## The version with Ktor

The usual way to write this service in Kotlin: `src/ktor`, with routing, `ContentNegotiation` with kotlinx.serialization, `StatusPages`, `Authentication` and `CORS`. It uses the database code, data classes, token check, flags and log of the other programs. The jar and the GraalVM program run on Netty with its defaults, the Kotlin/Native program on CIO.

| | hand-written server | Ktor |
|---|---:|---:|
| lines for HTTP, JSON input, routes, handlers and `main` | about 1,545 | 571 |
| jar, MB | 7.9 | 26.3 |
| Kotlin/Native program for x86-64-v3, MB | 7.3 | 9.7 |
| GraalVM program, MB | 28.2 | 52.8 |
| stop after SIGTERM, jar, ms | 10 | 1,027 |
| start of the GraalVM program, ms | 9 | 22 |

- About 7 MB of the jar are the HTTP/3 library that comes with Netty. The second for stopping is Netty's quiet period, a default.
- **It answers ordinary requests in the same way**, which the script checks before it measures. It does not copy how Go answers odd input, so it is not a drop-in replacement. Byte for byte it passes none of the 27 acceptance cases, mostly because it sends the CORS header only to requests with an `Origin`. Without such formalities 13 pass, and one more has the documented difference. The other 13 are odd input: the texts of a 400, the status of an empty body or an unknown content type, redirects to a clean path, and the debug pages, which it does not have.
- **Speed of the jar:** 0.8 to 0.9 times the hand-written server with eight connections. With one connection it is faster on the list and the login, and slower on one article. Why was not examined.
- **Speed on Kotlin/Native:** 0.8 to 0.9 times the hand-written server with eight connections, with more than twice the memory.
- **Speed with GraalVM:** 0.7 to 0.9 times the hand-written server with eight connections, and 0.6 to 0.7 times the same program as a jar. In return it starts in 22 ms instead of 780 and needs about a quarter of the memory.
- **GraalVM needs a little help with Ktor.** The first image could not be built: Netty asks to be initialised at build time and creates its loggers then, so logback and SLF4J have to be initialised at build time too. That is one line in `native-image.properties`. The metadata was recorded by the tracing agent like that of the other image. The answers were recorded and compared with those of the Ktor jar: they are the same, apart from log lines of Netty.
- **Clients that hang up slow down Ktor on Netty**, see [below](#a-client-that-leaves).

## The tuned version of gokt

[gokt-tuned](gokt-tuned/) is gokt-realworld with the same handlers, SQL and answers, and the same acceptance result. Three things differ, and none of them is a change to gokt itself. **[changes.md](gokt-tuned/changes.md) shows the code of each change** next to the port and the Kotlin programs:

| Step | What | Why |
|---|---|---|
| 1 | `BEGIN` and `COMMIT` are sent as statements on a connection of its own, with a context that is never cancelled | for a transaction of `database/sql`, Go starts a goroutine for the transaction and one for each result, only to be able to cancel them |
| 2 | one goroutine per connection runs all transactions; the requests queue for it | otherwise the connection goes from one waiting request to the next, and each time Go wakes a goroutine, often on another thread |
| 3 | `GOGC=400` instead of 100 | the live heap is a few megabytes, so Go collects it all the time under load, and with several threads that holds up the one that has the connection |

What it costs: about 12 MB more memory and a file of its own for the database access. `REALWORLD_QUEUE=off` leaves out step 2 and `GOGC=100` step 3, which is how the steps were measured.

Requests per second, eight threads, each step with the ones before it:

| | gokt | step 1 | step 2 | gokt tuned | gokt, SQLite in C | tuned, SQLite in C | original |
|---|---:|---:|---:|---:|---:|---:|---:|
| articles, in memory | 1,396 |  |  | 2,388 | 1,660 | 3,285 | 1,480 |
| articles, file, 1 connection | 1,494 | 1,530 | 1,760 | 2,679 | 1,638 | 3,345 |  |
| articles, file, 8 connections | 4,654 | 4,858 | 5,043 | 5,934 | 9,016 | 15,044 |  |
| article, in memory | 4,050 |  |  | 8,944 | 4,778 | 12,508 | 3,856 |
| article, file, 1 connection | 3,858 | 3,880 | 6,295 | 8,501 | 4,588 | 11,850 |  |
| article, file, 8 connections | 16,848 | 14,336 | 29,779 | 31,382 | 32,330 | 39,282 |  |
| login, in memory | 8,147 |  |  | 33,085 | 8,656 | 44,890 | 7,991 |
| login, file, 1 connection | 7,451 | 7,653 | 19,463 | 22,654 | 8,220 | 37,558 |  |
| login, file, 8 connections | 37,363 | 53,531 | 47,235 | 50,698 | 55,251 | 62,983 |  |
| write, in memory | 1,646 |  |  | 3,057 | 2,782 | 6,684 | 1,589 |
| edit, file, 8 connections | 2,675 | 3,153 | 3,239 | 3,888 | 3,142 | 7,537 |  |

```mermaid
---
config:
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#A9CDEE, #2F6DB0"
---
xychart-beta
    title "One article"
    x-axis ["gokt", "step 1", "step 2", "gokt tuned", "gokt, C", "tuned, C"]
    y-axis "requests per second" 0 --> 40000
    bar [16848, 14336, 29779, 31382, 32330, 39282]
    bar [3858, 3880, 6295, 8501, 4588, 11850]
```

The light bar is the throughput with eight connections, the dark bar in front of it the one with a single connection. "C" means SQLite in C.

| Gain over the step before | articles, 1 | article, 1 | login, 1 | articles, 8 | article, 8 | login, 8 |
|---|---:|---:|---:|---:|---:|---:|
| 1: no goroutines for cancelling | +2 % | +1 % | +3 % | +4 % | -15 % | +43 % |
| 2: one goroutine per connection | +15 % | +62 % | +154 % | +4 % | +108 % | -12 % |
| 3: `GOGC=400` | +52 % | +35 % | +16 % | +18 % | +5 % | +7 % |
| **all three** | +79 % | +120 % | +204 % | +28 % | +86 % | +36 % |
| SQLite in C on top | +25 % | +39 % | +66 % | +154 % | +25 % | +24 % |

- **With one connection the queue counts most, and it lets the garbage collector setting take effect.** After the queue, `GOGC=400` brings 16 to 52 %. For the port without a queue the same setting brings only 0 to 3 %, see [below](#settings-alone). The goroutines for cancelling cost 1 to 3 % there.
- **With eight connections the steps depend on each other.** Without goroutines for cancelling, a login gains 43 % and one article loses 15 %, which the queue more than makes up for. The sum counts here, not the single step.
- **The list of articles gains only 28 % with eight connections.** Only 3.5 of the eight threads are busy. The likely reason is the translated SQLite, whose connections share one page cache behind one lock: with SQLite in C, which has a cache per connection, the list gains another 154 %.
- **With SQLite in C, gokt tuned reaches the jar:** 1.1 to 2.1 times its throughput with one connection, 0.8 to 1.2 times with eight, and 1.8 times when writing, with a twelfth of the memory. The price is a C compiler for the build and a program that depends on the C library. This variant exists only for the measurement; its database error messages are worded differently, so it passes 22 of the 27 acceptance cases.
- **On one core the tuning brings only 2 to 4 %.** So what the port loses is not the work itself, but what happens between several threads while one of them has the connection.

## Settings alone

What each platform gives without a change to the program, eight threads, eight connections. The jars have the options of [jvm-tuned.options](scripts/jvm-tuned.options): `-XX:+UseParallelGC -Xmx64m -XX:+UseCompactObjectHeaders`, and an AOT cache on top.

| | gokt | gokt, `GOGC=400` | gokt tuned | jar | jar, 128 MB | jar, 64 MB | jar tuned | jar, Ktor | jar, Ktor, tuned |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| articles, requests per second | 4,654 | 5,065 | 5,934 | 19,738 | 19,531 | 19,170 | 19,329 | 17,916 | 18,046 |
| article, requests per second | 16,848 | 17,288 | 31,382 | 37,395 | 37,247 | 36,637 | 35,275 | 30,634 | 30,300 |
| login, requests per second | 37,363 | 39,272 | 50,698 | 53,285 | 53,430 | 52,503 | 52,231 | 45,250 | 43,979 |
| edit, requests per second | 2,675 | 2,551 | 3,888 | 3,972 | 3,969 | 3,954 | 3,990 | 4,798 | 4,504 |
| memory mean, one article, MB | 25 | 39 | 38 | 454 | 231 | 193 | 157 | 399 | 201 |
| memory at 500 requests per second, MB | 21 | 32 | 32 | 365 | 209 | 154 | 136 | 247 | 228 |
| until the first answer, ms | 7.0 | 9.2 |  | 269.9 | 278.2 | 267.4 | 89.7 | 780.2 | 254.6 |

- **The jar gives up a lot of memory for little.** A limit of 64 MB for the heap alone brings it from 454 to 199 MB. What is left is mostly not the heap, but the compiler, compiled code and classes. The other options bring it to 156 MB.
- **The AOT cache is what shortens the start**, from 270 to 90 ms, and with Ktor from 780 to 255.
- **`GOGC=400` alone changes little for gokt:** 3 to 9 % when reading with eight connections, for 12 MB more. It needs the queue to have a large effect.
- **The gap in memory stays.** Tuned, the jar needs about four times as much as gokt tuned. Before the tuning of both it was 18 times.

The options of the jar were chosen in short trials with single runs: with a heap of 128 MB, the serial, the parallel and the G1 collector differed by 1 % in throughput, ZGC was 7 % slower, and G1 and ZGC took about 60 MB more. A limit of 32 MB cost 6 %, with the serial collector. The programs with other settings start through a small shell script, which adds about 2 ms.

## Two faults

A reader's test of the first version showed both. They are fixed in all programs measured here. [repro.py](../gokt-realworld/repro.py) in gokt-realworld repeats them, for any of the programs.

**Edits failed with eight connections.** 16 clients change articles at the same time, 800 edits, of which some get a 500 with "database is locked":

| Failed edits of 800, one run | before | after |
|---|---:|---:|
| gokt | 624 | 0 |
| gokt tuned | 489 | 0 |
| gokt, SQLite in C | 482 | 0 |
| jar | 401 | 0 |
| GraalVM | 374 | 0 |
| jar, Ktor | 350 | 0 |
| Kotlin/Native, Ktor | 308 | 0 |
| Kotlin/Native | 157 | 0 |

GraalVM with Ktor and gokt tuned with SQLite in C came later or were not tried before; they have no failed edit either. The numbers after the fix are one run of the same 800 edits each. A longer load without a pause can still bring single edits to the limit of 5 s, see [edits with eight connections](#edits-with-eight-connections).

How many fail depends on timing, so the numbers do not rank the programs. The cause is the design that all of them share, not a compiler: a transaction that reads first and writes later needs the write lock in the middle. If another one has written meanwhile, SQLite refuses at once, and `busy_timeout` does not help. Now a transaction that writes begins with `BEGIN IMMEDIATE` and waits for the lock at the start. Transactions that only read still begin with a plain `BEGIN`, as they would otherwise wait for each other.

**The database in memory could be lost.** When a client left at a bad moment, every later request failed with "no such table: articles". The original Go program has this fault, and so had the port, with both SQLite drivers. A client that leaves cancels its query, and the driver interrupts SQLite. If the interrupt comes just as the query ends, `modernc.org/sqlite` 1.40.1 reports the connection as unusable and Go closes it, and a database in memory is gone with its only connection. With `modernc.org/sqlite`, the original lost its database in under a second in the hardest test, the port after 4 to 5 seconds. gokt tuned and the Kotlin programs never cancel a query and are not affected.

Now the port does not cancel a transaction that has begun either. A request that still waits for a connection gives up its place when its client leaves. The original is unchanged.

### A client that leaves

Six clients ask for a long list and hang up at once, again and again, for 10 s. Meanwhile another client asks for the ordinary list, one request after the other. One run each, with the database in memory:

| | answers in 10 s | median, ms | slowest, ms |
|---|---:|---:|---:|
| gokt | 8,690 | 1 | 20 |
| gokt tuned | 12,558 | 1 | 17 |
| Kotlin/Native | 24,598 | 0 | 81 |
| Kotlin/Native, Ktor | 20,476 | 0 | 284 |
| jar | 1,853 | 0 | 1,335 |
| jar, Ktor | 10 | 1,174 | 1,896 |
| GraalVM | 20,352 | 0 | 482 |
| GraalVM, Ktor | 15 | 43 | 1,960 |

Ktor on Netty, as a jar and with GraalVM, keeps working through the requests of clients that are long gone, and the one that waits hardly gets a turn. Afterwards all programs answer normally again. The number of requests that were given up differs from program to program, so this is a test of behaviour and no ranking.

## Lines of code

This is the comparison with the hand-written server; for Ktor see [above](#the-version-with-ktor).

Without blank lines and comments, counted by `scripts/loc.sh`. Tests, the schema and the OpenAPI file are left out.

| Part | gokt-realworld | realworld-kmp |
|---|---:|---:|
| main, middleware, health, debug pages | 268 | 190 |
| User.kt | 130 | 109 |
| Profile.kt | 50 | 43 |
| Article.kt | 218 | 208 |
| Comment.kt | 75 | 68 |
| Tag.kt | 13 | 11 |
| auth (JWT) | 24 | 96 |
| queries, transactions | 328 | 204 |
| **subtotal, the application** | 1,106 | 929 |
| database access, driver errors |  | 151 |
| HTTP server, routing, URLs |  | 620 |
| JSON reading, errors, escapes |  | 296 |
| flags, log, durations, quoting |  | 227 |
| declarations of the platform parts |  | 13 |
| `jvmMain` |  | 37 |
| `linuxX64Main` with `signals.def` |  | 83 |
| **total** | 1,106 | 2,356 |

The code of the application itself is shorter here, mostly because rows are read with less text. The JWT part is longer, as the library is missing.

By source set, `commonMain` has 2,236 lines, `jvmMain` 37 and `linuxX64Main` 83. Counted apart:

| | gokt-realworld | realworld-kmp |
|---|---:|---:|
| build files | 49 | 106, with the Ktor version 137 |
| Docker files |  | 5 |
| scripts to build, test and clean | 11 | 59 |
| GraalVM options and metadata, recorded by a tool |  | 158 |

gokt-realworld also has 2,204 lines of generated Go in `gen/`. The unit tests here have 329 lines and cover only the parts written by hand; the tests of gokt-realworld were not ported.

## Third-party libraries

### gokt-realworld (`go.mod`)

| Module | Version | Licence | Why |
|---|---|---|---|
| github.com/CaspianVahagn/gokotlin/rt | v0.22.6-alpha | Apache-2.0 | runtime support of gokt |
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
- The image with Ktor needed one more option, see [the version with Ktor](#the-version-with-ktor).
- It is linked against the glibc of the build image and needs 2.34 or newer, and zlib.
- The defaults of `native-image` were kept, with `-O2` and `--no-fallback`.

## Acceptance

`acceptance/run.sh` of gokt-realworld, unchanged: 27 cases with 1562 responses, plus logs, exit codes and database contents.

| Program | Result |
|---|---|
| gokt-realworld | 26/27 passed, 1 documented difference |
| gokt-tuned | 26/27 passed, 1 documented difference |
| `realworld-native` | 26/27 passed, 1 documented difference |
| `realworld-jvm` | 26/27 passed, 1 documented difference |
| `realworld-graal` | 26/27 passed, 1 documented difference |

The transcripts that the test keeps (`OUT=<dir>`) were compared as well: all 27 are byte for byte the same for gokt-realworld and the three Kotlin programs. The test masks times, latencies, ports and the like before it writes them.

The documented difference is `hostile/wrong-type-of-the-user`, the same as in gokt-realworld: for `{"user": 5}` the message names a Go type, an anonymous struct in the original. This project gives its classes the type names of gokt-realworld on purpose, and the transcript of this case is the same for all four. It does not count as an independent result.

The cases do not cover everything. A script also sent random connections with broken JSON, paths, headers, chunks and tokens to both sides and compared the answers with those of gokt-realworld: about 14,000 to the jar, 1,500 to the native program and 800 to the native image. It found several differences, which were fixed. These are known and remain:

- When a client goes away while its request waits for a connection, gokt-realworld drops the request. This project finishes it.
- gokt-realworld answers as soon as the first JSON value is complete or broken. This project reads the whole body first, so a client that stalls behind a complete value waits. With `Expect: 100-continue` and broken JSON, gokt-realworld may close the connection where this one keeps it.
- Bytes in a path that are neither escaped nor valid UTF-8 come back as U+FFFD in the `Location` of a redirect.

## Measurements

### What was measured

Start and load were taken on 31 December 2026, in one series of 120 minutes, on an AMD Ryzen 7 3700X (8 cores, 16 threads, 32 GB) with a desktop but no other work, Linux 7.3, with gokt 0.22.5-alpha, Go 1.27.2, Kotlin 2.5.0, Ktor 3.6.3, Temurin 25.0.5 and GraalVM Community 25.0.2, by `scripts/bench-all.sh`. 16 clients without a pause run on four cores of their own. Every run is a new process with a warm-up (3 s, the jars 14 s) and 5 s of measurement. Each value is the median of two runs.

gokt 0.22.5-alpha was not published yet: the programs were built from the commit of the release. It generates the same Go code for this service as 0.22.4-alpha.

This series replaces the first one, which was taken before [two faults](#two-faults) were fixed. The original Go program did not change in between, and still it was 5 to 21 % faster with a database this time; most Kotlin programs differ by less than 5 %. So a higher number of gokt than in an earlier version of this report is no progress of gokt. Compare only within this series.

No request failed, except a few [edits](#edits-with-eight-connections) of gokt tuned, also in its variants with the queue (step 2, and with SQLite in C).

| Column | Program |
|---|---|
| gokt | gokt-realworld, the port |
| gokt tuned | [gokt-tuned](#the-tuned-version-of-gokt); step 1 and step 2 are the same program without the later changes |
| gokt, SQLite in C; tuned, SQLite in C | the same two with SQLite in C through cgo, `github.com/mattn/go-sqlite3` instead of `modernc.org/sqlite`; only for this measurement |
| Kotlin/Native, jar, GraalVM | the three programs of this project |
| jar tuned | the same jar with other [settings](#settings-alone) |
| the same with Ktor | the [version with Ktor](#the-version-with-ktor), Kotlin/Native on CIO, the others on Netty |
| original | the Go program that gokt-realworld is a port of, only with the database in memory |

| Request | What it does |
|---|---|
| articles | list of 20 articles |
| article | one article, with a token |
| login | one query and a new token |
| write | a new article |
| edit | the same article changed by all clients; only with a file and eight connections |
| refused | a token with a wrong signature, 401; no database |
| invalid | a valid token and an article without a title, 422: token, JSON input and validation; no database |
| health | the smallest answer of the service; no database |

All programs give the same answers to these requests, apart from tokens, times and the version data of `/health`; the script checks this first, with one and with eight connections.

### What is the same for all

- **SQL.** The statements are the same text, in one transaction per request, and every statement is prepared anew. The original has the same queries, but reads without a transaction around them.
- **SQLite settings.** With `REALWORLD_CONNECTIONS=N`, N connections to a database file on a tmpfs: WAL, `foreign_keys=ON`, `synchronous=NORMAL`, `busy_timeout=5000`, `cache_size=-2000`, `mmap_size=0`, set on every connection. A free connection is reused in the same order, the one used last first. Without the variable there is one connection to a database in memory, the default of all programs.
- **Processor.** Go is compiled with `GOAMD64=v3`, Kotlin/Native with `x86-64-v3` as target CPU, and `native-image` compiles for x86-64-v3 by default. The JVM compiles for the machine that it runs on.

| SQLite | gokt, gokt tuned, original | with SQLite in C | all Kotlin programs |
|---|---|---|---|
| comes from | `modernc.org/sqlite` 1.40.1 | `mattn/go-sqlite3` 1.14.32 | `androidx.sqlite:sqlite-bundled` 2.7.1 |
| version | 3.50.4 | 3.50.4 | 3.50.1 |
| compiled | C translated to Go, by Go for v3 | by GCC 12.2, `-O2`, first x86-64 level | by Clang 19.1, first x86-64 level |
| threads | serialized | serialized | serialized |
| memory statistics | off | off | off |
| page cache | one for all connections, behind one lock | one per connection | one per connection |
| shared cache, progress callback | compiled in | left out | left out |
| `secure_delete` | off | on | on |

The options of the gokt programs with SQLite in C are set to those of androidx; the defaults of `go-sqlite3` differ. go-sqlite3 has no release with SQLite 3.50.1; 3.50.4 is the version of the translated library, so both have the same SQLite source and differ in its compilation, the options in the table and the driver.

### What could not be made the same

- **The HTTP server.** gokt-realworld and the original use Go's `net/http`. Three of the Kotlin programs have a few hundred lines written for this comparison, which do less; the other three have Ktor. The requests without a database show the difference of everything but SQLite; they do not separate the server from JSON, tokens and the log line.
- **The way an error is answered.** refused and invalid throw an exception in gokt-realworld (a Go panic) and in the Kotlin programs; the original returns.
- **SQLite in the Kotlin programs** is a finished library for the first x86-64 level, also in the program that is otherwise compiled for v3.
- **The page cache of the translated SQLite** is compiled with `ENABLE_MEMORY_MANAGEMENT`, so its connections share one cache and one lock. This concerns gokt with eight connections, and not the programs with SQLite in C.
- **Times.** The Go drivers turn a time column into a `time.Time` and the handlers format it; this project reads the text and rewrites it.
- **A client that goes away** no longer cancels a query that has begun, in any program but the original. `database/sql` still starts its goroutines for a transaction and its results, except in gokt tuned.
- GraalVM Community has no profile-guided optimisation. Oracle GraalVM would give another result.
- **Garbage collection.** Go starts collecting at a heap of 4 MB, the JVM may take a quarter of the 32 GB. All programs but the tuned ones have the defaults of their platform.

### Size

Of the programs as they are published, with the defaults of each toolchain.

| | gokt | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | GraalVM, Ktor |
|---|---:|---:|---:|---:|---:|---:|---:|
| program, MB | 17.7 | 7.3 | 9.6 | 7.9 | 26.3 | 28.2 | 52.8 |

- Without symbols, gokt has 11.9 MB and Kotlin/Native 5.6. For GraalVM it makes no difference.
- The jar needs a Java runtime. Together with one made by `jlink` from the four modules that it uses it takes 51 MB. A complete JDK is several times larger. The AOT cache of the tuned jar adds 28 MB, with Ktor 56.
- The native programs need the C library of the system, the gokt program needs nothing.

### Start

| | gokt | Kotlin/Native | Kotlin/Native, Ktor | jar | jar tuned | jar, Ktor | GraalVM | GraalVM, Ktor | original |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| until the first answer, ms | 7.0 | 12.7 | 16.5 | 269.9 | 89.7 | 780.2 | 9.2 | 21.8 | 5.8 |
| CPU time, ms | 0 | 10 | 10 | 570 | 260 | 1,840 | 0 | 10 | 0 |
| memory, MB | 14 | 28 | 36 | 97 | 71 | 152 | 26 | 57 | 14 |
| stop after SIGTERM, ms | 1 | 105 | 107 | 10 | 8 | 1,027 | 3 | 1,008 | 1 |

```mermaid
---
config:
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Start until the first answer"
    x-axis ["gokt", "Native", "Native, Ktor", "jar", "jar tuned", "jar, Ktor", "GraalVM", "GraalVM, Ktor", "original"]
    y-axis "ms" 0 --> 800
    bar [7.0, 12.7, 16.5, 269.9, 89.7, 780.2, 9.2, 21.8, 5.8]
```

### Reading with one and with eight connections

Eight threads for the server. Requests per second:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar tuned | jar, Ktor | GraalVM | GraalVM, Ktor |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| articles, in memory | 1,396 | 2,388 | 3,061 | 4,488 | 2,965 | 2,944 | 3,930 | 2,311 | 3,386 |
| articles, file, 1 connection | 1,494 | 2,679 | 3,119 | 3,678 | 2,904 | 2,900 | 3,764 | 2,283 | 3,180 |
| articles, file, 8 connections | 4,654 | 5,934 | 9,178 | 7,384 | 19,738 | 19,329 | 17,916 | 15,026 | 12,782 |
| article, in memory | 4,050 | 8,944 | 11,676 | 9,843 | 11,534 | 11,375 | 9,201 | 9,081 | 11,192 |
| article, file, 1 connection | 3,858 | 8,501 | 11,254 | 9,631 | 10,966 | 10,745 | 8,712 | 8,767 | 7,415 |
| article, file, 8 connections | 16,848 | 31,382 | 15,735 | 13,058 | 37,395 | 35,275 | 30,634 | 27,374 | 19,701 |
| login, in memory | 8,147 | 33,085 | 16,688 | 11,884 | 19,454 | 19,077 | 34,331 | 13,963 | 22,411 |
| login, file, 1 connection | 7,451 | 22,654 | 15,912 | 11,671 | 18,126 | 18,105 | 31,654 | 13,227 | 21,657 |
| login, file, 8 connections | 37,363 | 50,698 | 17,474 | 15,123 | 53,285 | 52,231 | 45,250 | 36,669 | 25,445 |

The database in a file: the light bar is the throughput with eight connections, the dark bar in front of it the one with a single connection.

```mermaid
---
config:
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#A9CDEE, #2F6DB0"
---
xychart-beta
    title "One article"
    x-axis ["gokt", "gokt tuned", "Native", "Native, Ktor", "jar", "jar tuned", "jar, Ktor", "GraalVM", "GraalVM, Ktor"]
    y-axis "requests per second" 0 --> 40000
    bar [16848, 31382, 15735, 13058, 37395, 35275, 30634, 27374, 19701]
    bar [3858, 8501, 11254, 9631, 10966, 10745, 8712, 8767, 7415]
```

```mermaid
---
config:
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#A9CDEE, #2F6DB0"
---
xychart-beta
    title "List of 20 articles"
    x-axis ["gokt", "gokt tuned", "Native", "Native, Ktor", "jar", "jar tuned", "jar, Ktor", "GraalVM", "GraalVM, Ktor"]
    y-axis "requests per second" 0 --> 22000
    bar [4654, 5934, 9178, 7384, 19738, 19329, 17916, 15026, 12782]
    bar [1494, 2679, 3119, 3678, 2904, 2900, 3764, 2283, 3180]
```

```mermaid
---
config:
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#A9CDEE, #2F6DB0"
---
xychart-beta
    title "Login"
    x-axis ["gokt", "gokt tuned", "Native", "Native, Ktor", "jar", "jar tuned", "jar, Ktor", "GraalVM", "GraalVM, Ktor"]
    y-axis "requests per second" 0 --> 60000
    bar [37363, 50698, 17474, 15123, 53285, 52231, 45250, 36669, 25445]
    bar [7451, 22654, 15912, 11671, 18126, 18105, 31654, 13227, 21657]
```

Latency (median / 99th percentile), CPU time per request with the number of cores in use, and memory (mean / highest), all with the database in a file:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar tuned | jar, Ktor | GraalVM | GraalVM, Ktor |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| articles, 1 connection: ms | 7.7 / 45.0 | 5.2 / 11.2 | 5.2 / 6.9 | 4.2 / 8.7 | 5.7 / 6.4 | 5.7 / 6.2 | 4.3 / 4.6 | 7.2 / 8.9 | 5.0 / 6.6 |
| articles, 1 connection: CPU µs (cores) | 883 (1.3) | 572 (1.5) | 846 (2.6) | 872 (3.1) | 593 (1.7) | 587 (1.7) | 404 (1.5) | 749 (1.7) | 620 (2.0) |
| articles, 1 connection: MB | 23 / 25 | 36 / 38 | 86 / 101 | 173 / 207 | 450 / 454 | 152 / 156 | 425 / 430 | 54 / 75 | 100 / 123 |
| article, 1 connection: ms | 2.9 / 18.1 | 1.7 / 3.7 | 1.2 / 2.9 | 1.5 / 5.3 | 1.4 / 1.8 | 1.4 / 1.9 | 1.9 / 2.1 | 1.7 / 3.1 | 2.2 / 4.0 |
| article, 1 connection: CPU µs (cores) | 372 (1.4) | 225 (1.9) | 322 (3.6) | 509 (4.9) | 261 (2.9) | 267 (2.9) | 253 (2.2) | 332 (2.9) | 425 (3.1) |
| article, 1 connection: MB | 23 / 24 | 36 / 37 | 124 / 147 | 201 / 226 | 453 / 462 | 131 / 140 | 399 / 404 | 34 / 75 | 105 / 137 |
| login, 1 connection: ms | 1.6 / 8.9 | 0.7 / 1.3 | 0.7 / 2.9 | 1.2 / 7.0 | 0.9 / 1.1 | 0.9 / 1.1 | 0.5 / 0.9 | 1.1 / 2.0 | 0.7 / 1.8 |
| login, 1 connection: CPU µs (cores) | 204 (1.5) | 131 (3.0) | 255 (4.1) | 457 (5.3) | 174 (3.1) | 169 (3.1) | 113 (3.6) | 196 (2.6) | 224 (4.9) |
| login, 1 connection: MB | 23 / 24 | 35 / 36 | 116 / 127 | 324 / 364 | 452 / 457 | 138 / 147 | 404 / 408 | 32 / 75 | 89 / 155 |
| articles, 8 connections: ms | 3.1 / 8.7 | 2.5 / 5.2 | 1.4 / 5.1 | 1.6 / 9.6 | 0.7 / 1.9 | 0.8 / 1.9 | 0.9 / 1.9 | 0.9 / 3.0 | 1.2 / 3.1 |
| articles, 8 connections: CPU µs (cores) | 746 (3.5) | 597 (3.5) | 563 (5.2) | 710 (5.2) | 333 (6.6) | 335 (6.5) | 292 (5.2) | 430 (6.5) | 418 (5.3) |
| articles, 8 connections: MB | 25 / 26 | 37 / 38 | 134 / 141 | 332 / 394 | 451 / 452 | 168 / 170 | 407 / 419 | 58 / 81 | 104 / 168 |
| article, 8 connections: ms | 0.9 / 2.3 | 0.5 / 1.2 | 0.7 / 3.0 | 1.0 / 7.0 | 0.4 / 1.0 | 0.4 / 1.1 | 0.5 / 1.0 | 0.5 / 2.5 | 0.8 / 2.5 |
| article, 8 connections: CPU µs (cores) | 265 (4.5) | 230 (7.2) | 297 (4.7) | 426 (5.6) | 168 (6.3) | 178 (6.3) | 168 (5.1) | 225 (6.2) | 273 (5.4) |
| article, 8 connections: MB | 25 / 26 | 38 / 39 | 132 / 146 | 328 / 355 | 454 / 455 | 157 / 163 | 399 / 411 | 88 / 119 | 118 / 194 |
| login, 8 connections: ms | 0.4 / 1.2 | 0.3 / 1.2 | 0.6 / 2.9 | 0.9 / 6.6 | 0.3 / 0.7 | 0.3 / 0.8 | 0.3 / 0.7 | 0.4 / 1.5 | 0.6 / 1.7 |
| login, 8 connections: CPU µs (cores) | 135 (5.0) | 120 (6.1) | 252 (4.4) | 355 (5.4) | 107 (5.7) | 109 (5.7) | 113 (5.1) | 158 (5.8) | 216 (5.5) |
| login, 8 connections: MB | 24 / 26 | 38 / 39 | 121 / 140 | 296 / 310 | 456 / 458 | 144 / 153 | 425 / 430 | 58 / 98 | 92 / 163 |

- **With one connection the port is slowest**, and so is the original Go program. It keeps only 1.3 to 1.5 of its eight threads busy, and with the database in memory it answers *more* requests on one thread than on eight. Most of the loss comes from handing the connection from thread to thread, and once that is solved, from frequent garbage collection, as the [steps of the tuning](#the-tuned-version-of-gokt) show. It is not the generated code.
- **The slowest requests improve most.** With one connection the 99th percentile of the port is 9 to 45 ms, of gokt tuned 1 to 11.
- **With eight connections the port answers 3.1 to 5.0 times as many requests as with one.** For a service with SQLite, several connections for reading are the first thing to do, before any tuning.
- **Ktor on Kotlin/Native varies for the list.** With one connection its two runs gave 3,029 and 4,328 requests per second. The median is no reliable value there.

### Writing

New articles, in memory, one connection, eight threads:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar tuned | jar, Ktor | GraalVM | GraalVM, Ktor |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| requests per second | 1,646 | 3,057 | 3,807 | 5,937 | 3,726 | 3,710 | 4,753 | 3,208 | 4,047 |
| latency p50 / p99, ms | 6.9 / 42.6 | 4.9 / 9.6 | 4.2 / 6.2 | 2.6 / 6.6 | 4.4 / 4.8 | 4.5 / 5.0 | 3.4 / 3.9 | 5.0 / 7.5 | 3.9 / 6.7 |
| CPU µs per request (cores) | 779 (1.3) | 462 (1.4) | 693 (2.6) | 604 (3.6) | 539 (2.0) | 538 (2.0) | 357 (1.7) | 666 (2.1) | 569 (2.3) |
| memory mean / highest, MB | 27 / 30 | 42 / 46 | 106 / 124 | 212 / 225 | 448 / 451 | 146 / 149 | 446 / 451 | 57 / 77 | 115 / 133 |

SQLite matters most here: with SQLite in C the port writes 69 % more, and gokt tuned twice as much, 6,684 per second.

### Edits with eight connections

All clients change the same article, each edit in a transaction that writes. SQLite lets one of them write at a time, the others wait up to 5 s for the lock (`busy_timeout`):

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar tuned | jar, Ktor | GraalVM | GraalVM, Ktor |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| requests per second | 2,675 | 3,888 | 4,729 | 7,066 | 3,972 | 3,990 | 4,798 | 3,278 | 3,096 |
| latency p50 / p99, ms | 2.5 / 17.2 | 1.9 / 4.0 | 1.8 / 4.0 | 1.2 / 4.6 | 2.4 / 35.8 | 2.4 / 35.8 | 0.4 / 55.6 | 2.9 / 55.9 | 0.8 / 79.3 |
| slowest edit, s | 3.2 | 4.5 | 2.7 | 3.5 | 1.2 | 1.1 | 0.9 | 0.5 | 0.6 |
| failed, both runs | 0 | 8 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| CPU µs per request (cores) | 510 (1.3) | 401 (1.6) | 613 (2.9) | 581 (4.1) | 387 (1.5) | 384 (1.5) | 270 (1.3) | 485 (1.6) | 492 (1.5) |
| memory mean / highest, MB | 24 / 26 | 37 / 37 | 95 / 133 | 157 / 199 | 451 / 453 | 142 / 149 | 463 / 471 | 55 / 76 | 102 / 124 |

- **More connections do not help here**, as only one can write. What counts is how long a transaction holds the lock.
- **Waiting is not fair.** SQLite has no queue for the lock: a connection that finds it taken sleeps and tries again. Whoever comes at the right moment is served, and in every program single edits waited much longer than the 99th percentile, from half a second to more than 4 s.
- **In gokt tuned a few edits failed**, 3 and 5 in two runs with about 31,000 edits each. They got "database is locked" after waiting for exactly 5 s, checked in a separate run that logged every error. Its eight goroutines take the next edit at once and so keep the lock busy, which probably makes it more likely that one of them never gets its turn. The others could reach the limit too when the load lasts longer. A service with many edits should let only one transaction write at a time and queue the rest itself.

### Without the database

gokt tuned and the tuned jar are left out: the first differs only with a database, the second was not measured here.

| Requests per second | gokt | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | GraalVM, Ktor | original |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| refused, 8 threads | 81,672 | 17,943 | 15,165 | 63,494 | 55,320 | 43,554 | 30,627 | 101,766 |
| invalid, 8 threads | 78,956 | 15,986 | 10,767 | 60,310 | 44,191 | 40,364 | 24,076 | 91,042 |
| health, 8 threads | 140,525 | 24,440 | 18,874 | 80,113 | 81,747 | 51,832 | 41,404 | 138,206 |
| refused, 1 thread | 22,991 | 5,994 | 4,444 | 18,330 | 23,618 | 11,134 | 10,994 | 29,839 |
| invalid, 1 thread | 22,140 | 5,703 | 2,872 | 17,432 | 17,268 | 9,314 | 7,586 | 26,227 |
| health, 1 thread | 43,352 | 9,182 | 5,868 | 24,663 | 39,940 | 15,004 | 18,420 | 42,545 |

```mermaid
---
config:
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Refused token, no database, 8 threads"
    x-axis ["gokt", "Native", "Native, Ktor", "jar", "jar, Ktor", "GraalVM", "GraalVM, Ktor", "original"]
    y-axis "requests per second" 0 --> 110000
    bar [81672, 17943, 15165, 63494, 55320, 43554, 30627, 101766]
```

CPU time per request in microseconds, with the cores in use:

| | gokt | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | GraalVM, Ktor | original |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| refused, 8 threads | 75 (6.1) | 249 (4.5) | 359 (5.4) | 83 (5.3) | 91 (5.0) | 127 (5.5) | 175 (5.4) | 58 (5.9) |
| invalid, 8 threads | 77 (6.1) | 262 (4.2) | 519 (5.6) | 89 (5.4) | 115 (5.1) | 139 (5.6) | 225 (5.4) | 65 (6.0) |
| health, 8 threads | 38 (5.3) | 170 (4.2) | 269 (5.1) | 59 (4.7) | 59 (4.8) | 97 (5.0) | 129 (5.3) | 39 (5.3) |
| refused, 1 thread | 38 (0.9) | 159 (0.9) | 216 (1.0) | 48 (0.9) | 37 (0.9) | 83 (0.9) | 86 (0.9) | 28 (0.8) |
| invalid, 1 thread | 39 (0.9) | 167 (0.9) | 336 (1.0) | 50 (0.9) | 53 (0.9) | 101 (0.9) | 125 (0.9) | 33 (0.8) |
| health, 1 thread | 18 (0.8) | 102 (0.9) | 162 (0.9) | 34 (0.8) | 21 (0.8) | 59 (0.9) | 50 (0.9) | 18 (0.8) |

- With eight threads gokt is ahead of all Kotlin programs. On one, the jar with Ktor is level with it on the refused token. The servers differ, so this is no statement about the compilers alone.
- `health` is as fast as in the original. `refused` and `invalid` reach 80 to 87 % of the original, which answers them without an exception; in gokt they are a Go panic that is caught.

### The same on one core

Requests per second:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | GraalVM, Ktor |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| articles, in memory | 2,185 | 2,268 | 2,324 | 1,825 | 5,094 | 4,768 | 3,420 | 3,340 |
| articles, file, 8 connections | 2,416 | 2,491 | 2,669 | 2,172 | 5,052 | 4,701 | 3,308 | 3,294 |
| article, in memory | 6,634 | 6,961 | 4,040 | 2,855 | 9,870 | 9,150 | 6,424 | 5,480 |
| article, file, 8 connections | 6,374 | 6,605 | 4,882 | 3,579 | 9,692 | 8,728 | 6,341 | 5,327 |
| login, in memory | 12,706 | 12,871 | 5,758 | 3,795 | 15,309 | 18,193 | 9,057 | 8,286 |
| login, file, 8 connections | 11,836 | 12,097 | 6,017 | 4,284 | 14,660 | 16,631 | 8,961 | 7,941 |

The jars lead here. The port is ahead of both Kotlin/Native programs on one article and the login. On the list, Kotlin/Native with the hand-written server is up to 10 % ahead of it.

### CPU and memory at 500 requests per second

One article, in memory, eight threads. All programs keep up:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar tuned | jar, Ktor | GraalVM | GraalVM, Ktor |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| latency p50 / p99, ms | 0.4 / 0.5 | 0.4 / 0.5 | 0.4 / 0.5 | 0.5 / 0.7 | 0.3 / 0.4 | 0.3 / 0.4 | 0.4 / 0.5 | 0.4 / 0.4 | 0.4 / 0.5 |
| CPU µs per request (cores) | 430 (0.2) | 372 (0.2) | 400 (0.2) | 566 (0.3) | 632 (0.3) | 332 (0.2) | 462 (0.2) | 442 (0.2) | 350 (0.2) |
| memory mean / highest, MB | 21 / 22 | 32 / 33 | 35 / 47 | 67 / 71 | 365 / 382 | 136 / 144 | 247 / 253 | 74 / 74 | 102 / 102 |

At an everyday load nobody notices a difference in speed. What remains is memory.

### Builds

Taken on 31 December 2026 with gokt 0.22.5-alpha, again built from the commit of the release. Each in a new container with 8 threads and 8 GB, downloads present, no network, three runs, medians. "Cold" starts from the sources only: nothing built, no daemon, an empty Go build cache. "Change" is another text in one handler. gokt means `gokt build` and `go build`. The time of GraalVM includes the jar that it starts from.

| | gokt | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | GraalVM, Ktor |
|---|---:|---:|---:|---:|---:|---:|---:|
| cold, s | 29.5 | 62.4 | 88.1 | 15.7 | 18.3 | 51.4 | 73.4 |
| change, daemon warm, s | 5.7 | 49.9 | 74.8 | 4.1 | 5.9 | 40.2 | 62.0 |
| change, no daemon, s | 10.5 | 60.2 | 86.3 | 15.7 | 18.6 | 51.4 | 74.2 |
| nothing changed, daemon warm, s | 0.1 | 0.8 | 1.0 | 0.6 | 0.7 | 36.4 | 56.8 |
| CPU time cold, s | 122 | 146 | 192 | 57 | 66 | 297 | 435 |
| CPU time of a change, daemon warm, s | 17 | 121 | 167 | 15 | 18 | 258 | 391 |
| highest memory cold, MB | 1,667 | 1,798 | 2,327 | 1,249 | 1,315 | 2,617 | 3,966 |
| highest memory of a change, daemon warm, MB | 1,129 | 2,468 | 3,233 | 1,689 | 1,805 | 2,997 | 4,520 |

```mermaid
---
config:
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Build after a change, daemon warm"
    x-axis ["gokt", "Native", "Native, Ktor", "jar", "jar, Ktor", "GraalVM", "GraalVM, Ktor"]
    y-axis "seconds" 0 --> 100
    bar [5.7, 49.9, 74.8, 4.1, 5.9, 40.2, 62.0]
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
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Memory under load"
    x-axis ["gokt", "gokt tuned", "Native", "Native, Ktor", "jar", "jar tuned", "jar, Ktor", "GraalVM", "GraalVM, Ktor"]
    y-axis "MB" 0 --> 500
    bar [25, 38, 132, 328, 454, 157, 399, 88, 118]
```

- Resident memory is not the whole story for a container limit, but it is the same measure for all. The jars take what the machine offers: their heap may grow to a quarter of the 32 GB. With a [limit](#settings-alone) they need a third.
- Ktor on Kotlin/Native needs the most when it has only one core, up to 1,327 MB.

### What to keep in mind

- The clients ran on the same machine as the server, on cores of their own. They never used more than 4.9 of their 8 threads.
- Kotlin/Native with the hand-written server serves at most 960 connections of clients at a time; the load used 16.

### What this says about each platform

- **gokt:** its limits here are those of Go's libraries, one connection shared by many goroutines and SQLite translated from C, and of Go's default for the garbage collector. All three can be changed in the program. Its strength is memory and start, and there the tuned jar does not catch up.
- **The jar** has the best compiler for long-running code, and it shows in the CPU time: with a database both jars need the least per request at full load. They pay with memory and start-up time, and a few options lower that price by two thirds (with Ktor the memory by half).
- **GraalVM** is the middle: it starts almost like gokt, reaches 69 to 76 % of the jar with eight connections and needs a fifth to an eighth of its memory. Next to the tuned jar it still needs a third to a little more than half. Every change costs almost a complete build.
- **Kotlin/Native** does well with one connection and stays behind with several. On requests without a database it is the slowest by far, with the hand-written server and with Ktor.
