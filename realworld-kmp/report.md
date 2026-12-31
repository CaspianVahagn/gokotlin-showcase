# The same service with gokt and with Kotlin Multiplatform

[gokt-realworld](../gokt-realworld/) is Kotlin that gokt turns into Go source code. This directory holds the same service as an ordinary Kotlin Multiplatform project, built with Kotlin/Native, as a jar and as a GraalVM native image, and also as a version on a Ktor server. This report compares speed, memory, builds, code and libraries.

## In short

**No program wins everywhere. For this service gokt is the best choice if low memory, a quick start and short builds count, and the jar if the highest throughput on a database counts.**

- **Speed with a database:** the jar is the fastest with eight connections, at 1.4 to 3.9 times the requests of the port. With one connection the Kotlin programs are ahead of the port too, by a factor of 2.2 to 3.0 for the jar.
- **[Tuning](#the-candidates) closes much of that gap.** Three small changes to the gokt service make it 1.9 to 2.9 times as fast with one connection and 1.2 to 1.8 times with eight. It then keeps up with the jar on a login with eight connections, and stays far behind on the list of articles. The Kotlin programs did not get such a round.
- **Speed without a database:** gokt is the fastest, 1.3 to 1.8 times the jar and 4.6 to 5.7 times Kotlin/Native.
- **The translation costs little.** The port is as fast as the Go program that it was ported from, within 6 % on every request with a database.
- **Memory under load:** gokt 21 to 27 MB, tuned 35 to 42, GraalVM 32 to 95, Kotlin/Native 95 to 138 and with Ktor up to 349, both jars about 400 to 470 (means, eight threads).
- **Builds after a change:** the jar 4.0 s, gokt 5.6 s, GraalVM 40 s, Kotlin/Native 50 s.

> **Two faults were fixed after this measurement**, see [Two faults found afterwards](#two-faults-found-afterwards). They touch how a transaction begins and what happens when a client leaves, in all versions. The numbers here are those of the code before the fixes and will be measured again, together with edits on eight connections, a jar with a small heap and the builds.

### The candidates

All of them are the same service, written in Kotlin. They differ in what the compiler makes of it.

**gokt** (the port) turns the Kotlin code into Go source code, and the Go toolchain compiles that to one program.
- *Good:* small memory, a start in milliseconds, quick builds, one file that needs nothing else, and all Go libraries.
- *Price:* Go libraries instead of the Kotlin and Java ones, and gokt is still an alpha version. Go compiles ahead of time and cannot optimise further while the program runs.

**gokt tuned** is the same service, changed in three places. "Tuned" means here: a queue in front of each database connection, no extra work for cancelling queries, and a garbage collector that runs less often. The answers and the SQL are the same, and gokt itself is not changed. Details are in [The tuned version of gokt](#the-tuned-version-of-gokt), the code of every change in [changes.md](gokt-tuned/changes.md).
- *Good:* 1.2 to 2.9 times the throughput of the port with a database file, depending on the request.
- *Price:* about 12 MB more memory, one more file of code, and a query that has begun is finished even if the client has left.

**Jar** is Kotlin in its usual form: bytecode that a Java runtime executes. The runtime watches the program and compiles the busy parts to machine code while it runs.
- *Good:* the highest throughput with a database, quick builds, and every Java library.
- *Price:* a Java runtime on the target machine, a start of about 0.3 s, a warm-up until it is fast, and the most memory.

**GraalVM** compiles that jar ahead of time to a native program with `native-image`.
- *Good:* starts almost like gokt and needs far less memory than the jar.
- *Price:* `native-image` must know at build time what the program will use. What is looked up only at run time (reflection, calls from C libraries, resource files) has to be listed in `reachability-metadata.json`. If an entry is missing, the build still succeeds and the program fails when it gets there. Here the file has 157 lines, recorded by a tool while the jar was running, and it has to be checked again after each new library. Each build takes about 40 s.

**Kotlin/Native** compiles Kotlin through LLVM straight to machine code, without Java.
- *Good:* the smallest program, a quick start, and direct calls to C libraries.
- *Price:* a toolchain of its own (compiler, LLVM and system headers) that is downloaded first, the slowest builds after a change, and only libraries that are published for Kotlin/Native. Things that Java or Go bring along may be missing: here signals needed 20 lines of C.

**With Ktor** means the jar or the Kotlin/Native program on a common server framework instead of the HTTP server written for this comparison. It shows the usual way, with little more than a third of the code for that part.

### Why a tuned version is a bit more fair

The defaults of the platforms are far apart, and the port is measured with those of Go:

| Default | gokt | gokt tuned | jar | GraalVM, Kotlin/Native |
|---|---|---|---|---|
| when the garbage collector starts | from a heap of 4 MB | from 16 MB | the heap begins at about 500 MB on this machine and may grow to 8 GB | GraalVM: the heap may grow to 80 % of the memory; Kotlin/Native decides by memory pressure and a timer |
| a client leaves during a query | the query is cancelled, which takes extra goroutines for each one | it is finished | it is finished | it is finished |

- **Memory:** Java takes much memory first and cleans up rarely. Go keeps the heap small and cleans up all the time. That is why the port needs so little memory, and also a reason why it is slower. `GOGC=400` moves Go one step towards Java, and it still needs less than a tenth of the jar's memory.
- **Cancelling:** the port does work that the Kotlin programs do not do. Without it, all do the same.
- **The queue is different.** It makes up for no default, it is a real optimisation of how the connection is shared. The Kotlin programs did not get anything like it, so the comparison with gokt tuned is not entirely even. Read the port as "written without tuning", and gokt tuned as "what is possible with a little work".

### Which one to take

| If this matters most | Take | Why |
|---|---|---|
| highest throughput with a database | the jar | with eight connections 1.4 to 3.9 times the port and 1.0 to 3.3 times gokt tuned |
| throughput without a database | gokt | 1.3 to 1.8 times the jar, 1.8 to 2.7 times GraalVM, 4.6 to 5.7 times Kotlin/Native (eight threads) |
| memory | gokt | about 25 MB under load, 37 tuned; the next one, GraalVM, needs 32 to 95 |
| start | gokt or GraalVM | 7 and 9 ms; Kotlin/Native 13, the jar 289, with Ktor 778 |
| smallest file | Kotlin/Native | 7.3 MB; gokt 18.2, or 11.9 without symbols |
| short builds after a change | the jar or gokt | 4.0 and 5.6 s; the other two 40 s and more |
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
    cScale4: "#009E73"
    radar:
      curveOpacity: 0.06
      curveStrokeWidth: 3
---
radar-beta
    title Strengths (100 = best of the seven programs)
    axis db8["Database, 8 connections"]
    axis db1["Database, 1 connection"]
    axis write["Writing"]
    axis nodb["No database"]
    axis cpu["Little CPU time"]
    axis mem["Little memory"]
    axis start["Quick start"]
    axis build["Quick build"]
    axis size["Small program"]
    curve gokt["gokt"]{44, 32, 24, 100, 56, 100, 100, 71, 40}
    curve gokttuned["gokt tuned"]{62, 76, 50, 100, 69, 67, 100, 71, 40}
    curve native["Kotlin/Native"]{40, 81, 59, 20, 51, 19, 50, 8, 100}
    curve jvm["jar"]{100, 83, 59, 69, 99, 5, 2, 100, 14}
    curve graal["GraalVM"]{73, 64, 52, 47, 72, 36, 72, 10, 26}
    max 100
    min 0
    ticks 5
    graticule polygon
```

The best of the seven programs gets 100 points in each discipline, the others their share of it: 50 points mean half the throughput, or twice the time, memory or size. Several requests are combined with the geometric mean. All speeds are with eight threads. The two Ktor programs are only in the table, to keep the picture readable.

| Points | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | Measured as |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| Database, 8 connections | 44 | 62 | 40 | 34 | **100** | 86 | 73 | requests per second, file, 8 connections: articles, article, login |
| Database, 1 connection | 32 | 76 | 81 | 71 | 83 | **100** | 64 | the same with 1 connection |
| Writing | 24 | 50 | 59 | **100** | 59 | 77 | 52 | requests per second: write, in memory |
| No database | **100** | **100** | 20 | 15 | 69 | 60 | 47 | requests per second: refused, invalid, health |
| Little CPU time | 56 | 69 | 51 | 37 | 99 | **100** | 72 | CPU time per request with a database, 8 connections |
| Little memory | **100** | 67 | 19 | 7 | 5 | 6 | 36 | mean memory with a database, 8 connections |
| Quick start | **100** | **100** | 50 | 40 | 2 | 1 | 72 | time until the first answer |
| Quick build | 71 | 71 | 8 |  | **100** |  | 10 | build after a change, daemon warm |
| Small program | 40 | 40 | **100** | 75 | 14 |  | 26 | what is needed to run it; the jar with its runtime |

The area of a shape is no overall score. It depends on the order of the axes, and how much a discipline counts depends on the service. An empty cell was not measured. Start, build, size and the requests without a database are those of the port for gokt tuned as well: the tuning touches neither.

### How far this carries

- One small service on one machine, with two to eight runs of 5 s per value. Differences below about 10 % say nothing. Factors of two and more, memory and build times are solid for this service.
- **Only gokt got a tuning round.** The port is the fair comparison for "written once, not optimised". gokt tuned shows what the platform can give, and nobody has looked for the same in the Kotlin programs. Which of its changes make the comparison [more even](#why-a-tuned-version-is-a-bit-more-fair), and which do not, is explained above.
- **The HTTP server of the three Kotlin programs is written by hand** and used nowhere else, see [HTTP](#http). The two Ktor programs show the usual way.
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

The usual way to write this service in Kotlin: `src/ktor`, with routing, `ContentNegotiation` with kotlinx.serialization, `StatusPages`, `Authentication` and `CORS`. It uses the database code, data classes, token check, flags and log of the other programs. The jar runs on Netty with its defaults, the Kotlin/Native program on CIO.

| | hand-written server | Ktor |
|---|---:|---:|
| lines for HTTP, JSON input, routes, handlers and `main` | about 1,545 | 571 |
| jar, MB | 7.9 | 26.3 |
| Kotlin/Native program for x86-64-v3, MB | 7.3 | 9.7 |
| stop after SIGTERM, jar, ms | 11 | 1,027 |

- About 7 MB of the jar are the HTTP/3 library that comes with Netty. The second for stopping is Netty's quiet period, a default.
- **It answers ordinary requests in the same way**, which the script checks before it measures. It does not copy how Go answers odd input, so it is not a drop-in replacement. Byte for byte it passes none of the 27 acceptance cases, mostly because it sends the CORS header only to requests with an `Origin`. Without such formalities 13 pass, and one more has the documented difference. The other 13 are odd input: the texts of a 400, the status of an empty body or an unknown content type, redirects to a clean path, and the debug pages, which it does not have.
- **Speed of the jar:** 0.8 to 0.9 times the hand-written server with eight connections. With one connection it is faster on the list and the login, and slower on one article. Why was not examined.
- **Speed on Kotlin/Native:** 0.8 to 0.9 times the hand-written server with eight connections, with more than twice the memory.

## The tuned version of gokt

[gokt-tuned](gokt-tuned/) is gokt-realworld with the same handlers, SQL and answers, and the same acceptance result. Three things differ, and none of them is a change to gokt itself. **[changes.md](gokt-tuned/changes.md) shows the code of each change** next to the port and the Kotlin programs:

| Step | What | Why |
|---|---|---|
| 1 | `BEGIN` and `COMMIT` are sent as statements on a connection of its own, with a context that is never cancelled | for a transaction of `database/sql`, Go starts a goroutine for the transaction and one for each result, and `modernc.org/sqlite` one for each statement, only to notice when the client leaves |
| 2 | one goroutine per connection runs all transactions; the requests queue for it | otherwise the connection goes from one waiting request to the next, and each time Go wakes a goroutine, often on another thread |
| 3 | `GOGC=400` instead of 100 | the live heap is a few megabytes, so Go collects it all the time under load, and with several threads that holds up the one that has the connection |

What it costs: about 12 MB more memory, 28 more lines than the measured port, and a transaction that has begun is finished even if its client has left, as in the Kotlin programs. `REALWORLD_QUEUE=off` leaves out step 2 and `GOGC=100` step 3, which is how the steps were measured.

Requests per second, eight threads, each step with the ones before it:

| | gokt | step 1 | step 2 | gokt tuned | gokt, SQLite in C | tuned, SQLite in C | original |
|---|---:|---:|---:|---:|---:|---:|---:|
| articles, in memory | 1,153 | 1,236 | 1,391 | 2,215 | 1,272 | 3,127 | 1,222 |
| articles, file, 1 connection | 1,288 | 1,346 | 1,548 | 2,509 | 1,222 | 3,131 |  |
| articles, file, 8 connections | 5,066 | 4,768 | 5,205 | 5,914 | 7,380 | 14,822 |  |
| article, in memory | 3,782 | 3,848 | 6,036 | 8,863 | 4,161 | 11,578 | 3,678 |
| article, file, 1 connection | 3,634 | 3,723 | 5,703 | 8,308 | 3,974 | 11,422 |  |
| article, file, 8 connections | 17,316 | 14,126 | 29,552 | 31,099 | 29,472 | 38,442 |  |
| login, in memory | 7,530 | 7,650 | 25,943 | 30,591 | 7,935 | 43,488 | 7,575 |
| login, file, 1 connection | 7,033 | 7,341 | 17,131 | 20,488 | 7,440 | 34,709 |  |
| login, file, 8 connections | 37,761 | 52,885 | 47,148 | 50,125 | 51,827 | 62,422 |  |
| write, in memory | 1,420 | 1,947 | 2,338 | 3,022 | 2,392 | 6,229 | 1,410 |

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
    bar [17316, 14126, 29552, 31099, 29472, 38442]
    bar [3634, 3723, 5703, 8308, 3974, 11422]
```

The light bar is the throughput with eight connections, the dark bar in front of it the one with a single connection. "C" means SQLite in C.

| Gain over the step before | articles, 1 | article, 1 | login, 1 | articles, 8 | article, 8 | login, 8 |
|---|---:|---:|---:|---:|---:|---:|
| 1: no goroutines for cancelling | +5 % | +2 % | +4 % | -6 % | -18 % | +40 % |
| 2: one goroutine per connection | +15 % | +53 % | +133 % | +9 % | +109 % | -11 % |
| 3: `GOGC=400` | +62 % | +46 % | +20 % | +14 % | +5 % | +6 % |
| **all three** | +95 % | +129 % | +191 % | +17 % | +80 % | +33 % |
| SQLite in C on top | +25 % | +37 % | +69 % | +151 % | +24 % | +25 % |

- **With one connection, the queue and the garbage collector are what counts.** The goroutines for cancelling cost only 2 to 5 % there.
- **With eight connections the steps depend on each other.** Without goroutines for cancelling, a login gains 40 % and one article loses 18 %, which the queue more than makes up for. The sum counts here, not the single step.
- **The list of articles gains only 17 % with eight connections.** Only 3.5 of the eight threads are busy. The likely reason is the translated SQLite, whose connections share one page cache behind one lock: with SQLite in C, which has a cache per connection, the list gains another 151 %.
- **With SQLite in C, gokt tuned reaches the jar:** 1.0 to 1.9 times its throughput with one connection, 0.8 to 1.2 times with eight, and 1.7 times when writing, with a twelfth of the memory. The price is a C compiler for the build and a program that depends on the C library. This variant exists only for the measurement; its database error messages are worded differently, so it passes 22 of the 27 acceptance cases.
- **On one core the tuning brings only 5 to 10 %.** `GOGC=400` makes no difference there beyond 2 %. So what the port loses is not the work itself, but what happens between several threads while one of them has the connection.

## Two faults found afterwards

A reader's test showed both. [repro.py](../gokt-realworld/repro.py) in gokt-realworld repeats them, for any of the programs.

**Edits failed with eight connections.** 16 clients change articles at the same time, 800 edits, of which some get a 500 with "database is locked":

| Failed edits of 800, one run | before | after |
|---|---:|---:|
| gokt | 624 | 0 |
| gokt tuned | 489 | 0 |
| gokt, SQLite in C | 482 | 0 |
| jar | 401 | 0 |
| GraalVM | 374 | not built yet |
| jar, Ktor | 350 | 0 |
| Kotlin/Native, Ktor | 308 | not built yet |
| Kotlin/Native | 157 | not built yet |

How many fail depends on timing, so the numbers do not rank the programs. The cause is the design that all of them share, not a compiler: a transaction that reads first and writes later needs the write lock in the middle. If another one has written meanwhile, SQLite refuses at once, and `busy_timeout` does not help. Now a transaction that writes begins with `BEGIN IMMEDIATE` and waits for the lock at the start. Transactions that only read still begin with a plain `BEGIN`, as they would otherwise wait for each other.

**The database in memory could be lost.** When a client left at a bad moment, every later request failed with "no such table: articles". The original Go program has this fault, and so had the port, with both SQLite drivers. A client that leaves cancels its query, and the driver interrupts SQLite. If the interrupt comes just as the query ends, `modernc.org/sqlite` 1.40.1 reports the connection as unusable and Go closes it, and a database in memory is gone with its only connection. With `modernc.org/sqlite`, the original lost its database in under a second in the hardest test, the port after 4 to 5 seconds. gokt tuned and the Kotlin programs never cancel a query and are not affected.

Now the port does not cancel a transaction that has begun either. A request that still waits for a connection gives up its place when its client leaves. The original is unchanged.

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
| build files | 49 | 106 |
| Docker files |  | 5 |
| scripts to build, test and clean | 11 | 58 |
| GraalVM options and metadata, recorded by a tool |  | 158 |

gokt-realworld also has 2,204 lines of generated Go in `gen/`. The unit tests here have 329 lines and cover only the parts written by hand; the tests of gokt-realworld were not ported.

## Third-party libraries

### gokt-realworld (`go.mod`)

| Module | Version | Licence | Why |
|---|---|---|---|
| github.com/CaspianVahagn/gokotlin/rt | v0.22.4-alpha | Apache-2.0 | runtime support of gokt |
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

Start and load were taken on 31 December 2026, in three series of 94, 49 and 11 minutes, on an AMD Ryzen 7 3700X (8 cores, 16 threads, 32 GB) with a desktop but no other work, Linux 7.3, with gokt 0.22.4-alpha, Go 1.27.2, Kotlin 2.5.0, Ktor 3.6.3, Temurin 25.0.5 and GraalVM Community 25.0.2, by `scripts/bench-all.sh`. 16 clients without a pause run on four cores of their own. Every run is a new process with a warm-up (3 s, the jars 14 s) and 5 s of measurement. The tables show medians.

The first series had all programs but the steps of gokt tuned. The second had gokt, the steps, Ktor on Kotlin/Native and the original. The programs that ran in both differ by 1 % in the median, and their runs are combined. The third repeated the values of the second that varied by more than 15 %. No request failed.

| Column | Program |
|---|---|
| gokt | gokt-realworld, the port |
| gokt tuned | [gokt-tuned](#the-tuned-version-of-gokt); step 1 and step 2 are the same program without the later changes |
| gokt, SQLite in C; tuned, SQLite in C | the same two with SQLite in C through cgo, `github.com/mattn/go-sqlite3` instead of `modernc.org/sqlite`; only for this measurement |
| Kotlin/Native, jar, GraalVM | the three programs of this project |
| Kotlin/Native, Ktor; jar, Ktor | the [version with Ktor](#the-version-with-ktor), on CIO and on Netty |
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

- **The HTTP server.** gokt-realworld and the original use Go's `net/http`. Three of the Kotlin programs have a few hundred lines written for this comparison, which do less; the other two have Ktor. The requests without a database show the difference of everything but SQLite; they do not separate the server from JSON, tokens and the log line.
- **The way an error is answered.** refused and invalid throw an exception in gokt-realworld (a Go panic) and in the Kotlin programs; the original returns.
- **SQLite in the Kotlin programs** is a finished library for the first x86-64 level, also in the program that is otherwise compiled for v3.
- **The page cache of the translated SQLite** is compiled with `ENABLE_MEMORY_MANAGEMENT`, so its connections share one cache and one lock. This concerns gokt with eight connections, and not the programs with SQLite in C.
- **Times.** The Go drivers turn a time column into a `time.Time` and the handlers format it; this project reads the text and rewrites it.
- **A client that goes away** cancels its query in the Go programs. To make that possible, `modernc.org/sqlite` starts a goroutine for every statement and go-sqlite3 one for every row, so part of the difference between the two comes from the drivers and not from SQLite. gokt tuned and the Kotlin programs do not cancel queries.
- **Writing with several connections** was not measured. SQLite has one writer at a time, whatever the number of connections.
- GraalVM Community has no profile-guided optimisation. Oracle GraalVM would give another result.
- **Garbage collection.** Go starts collecting at a heap of 4 MB, the JVM may take a quarter of the 32 GB. All programs but gokt tuned have the defaults of their platform.

### Size

Of the programs as they are published, with the defaults of each toolchain.

| | gokt | Kotlin/Native | jar | GraalVM |
|---|---:|---:|---:|---:|
| program, MB | 18.2 | 7.3 | 7.9 | 28.2 |
| without symbols, MB | 11.9 | 5.6 | | 28.2 |
| with what it needs to run, MB | 18.2 | 7.3 | 51 | 28.2 |

The 51 MB are the jar and a runtime made with `jlink` from the four modules that it uses. A complete JDK is several times larger. The native programs need the C library of the system, the gokt program needs nothing.

### Start

| | gokt | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | original |
|---|---:|---:|---:|---:|---:|---:|---:|
| until the first answer, ms | 6.6 | 13.2 | 16.4 | 289.4 | 778.3 | 9.2 | 6.7 |
| CPU time, ms | 0 | 10 | 10 | 610 | 1,930 | 0 | 0 |
| memory, MB | 14 | 28 | 35 | 102 | 156 | 26 | 14 |
| stop after SIGTERM, ms | 2 | 104 | 107 | 11 | 1,027 | 3 | 1 |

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
    x-axis ["gokt", "Native", "Native, Ktor", "jar", "jar, Ktor", "GraalVM", "original"]
    y-axis "ms" 0 --> 800
    bar [6.6, 13.2, 16.4, 289.4, 778.3, 9.2, 6.7]
```

### Reading with one and with eight connections

Eight threads for the server. Requests per second:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM |
|---|---:|---:|---:|---:|---:|---:|---:|
| articles, in memory | 1,153 | 2,215 | 2,956 | 4,453 | 2,886 | 3,769 | 2,271 |
| articles, file, 1 connection | 1,288 | 2,509 | 2,888 | 3,024 | 2,771 | 3,668 | 2,224 |
| articles, file, 8 connections | 5,066 | 5,914 | 8,892 | 7,372 | 19,631 | 17,811 | 14,954 |
| article, in memory | 3,782 | 8,863 | 12,079 | 9,851 | 11,511 | 9,058 | 9,130 |
| article, file, 1 connection | 3,634 | 8,308 | 11,050 | 9,679 | 11,014 | 8,634 | 8,714 |
| article, file, 8 connections | 17,316 | 31,099 | 15,511 | 12,906 | 37,209 | 30,125 | 27,254 |
| login, in memory | 7,530 | 30,591 | 16,294 | 11,830 | 19,467 | 33,779 | 14,038 |
| login, file, 1 connection | 7,033 | 20,488 | 16,119 | 11,703 | 17,932 | 30,767 | 12,982 |
| login, file, 8 connections | 37,761 | 50,125 | 17,306 | 15,011 | 51,701 | 44,558 | 36,098 |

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
    x-axis ["gokt", "gokt tuned", "Native", "Native, Ktor", "jar", "jar, Ktor", "GraalVM"]
    y-axis "requests per second" 0 --> 40000
    bar [17316, 31099, 15511, 12906, 37209, 30125, 27254]
    bar [3634, 8308, 11050, 9679, 11014, 8634, 8714]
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
    x-axis ["gokt", "gokt tuned", "Native", "Native, Ktor", "jar", "jar, Ktor", "GraalVM"]
    y-axis "requests per second" 0 --> 22000
    bar [5066, 5914, 8892, 7372, 19631, 17811, 14954]
    bar [1288, 2509, 2888, 3024, 2771, 3668, 2224]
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
    x-axis ["gokt", "gokt tuned", "Native", "Native, Ktor", "jar", "jar, Ktor", "GraalVM"]
    y-axis "requests per second" 0 --> 60000
    bar [37761, 50125, 17306, 15011, 51701, 44558, 36098]
    bar [7033, 20488, 16119, 11703, 17932, 30767, 12982]
```

Latency (median / 99th percentile), CPU time per request with the number of cores in use, and memory (mean / highest), all with the database in a file:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM |
|---|---:|---:|---:|---:|---:|---:|---:|
| articles, 1 connection: ms | 8.9 / 53.0 | 5.4 / 11.4 | 5.3 / 7.9 | 5.2 / 9.9 | 5.8 / 6.6 | 4.3 / 5.1 | 7.3 / 9.0 |
| articles, 1 connection: CPU µs (cores) | 1,052 (1.4) | 611 (1.5) | 902 (2.6) | 1,042 (3.1) | 613 (1.7) | 421 (1.5) | 775 (1.7) |
| articles, 1 connection: MB | 22 / 25 | 36 / 38 | 95 / 116 | 180 / 256 | 449 / 450 | 427 / 432 | 56 / 75 |
| article, 1 connection: ms | 3.2 / 19.0 | 1.7 / 3.6 | 1.3 / 3.2 | 1.5 / 5.4 | 1.4 / 1.8 | 1.9 / 2.3 | 1.7 / 3.1 |
| article, 1 connection: CPU µs (cores) | 404 (1.5) | 232 (1.9) | 326 (3.6) | 509 (4.9) | 266 (2.9) | 257 (2.2) | 329 (2.9) |
| article, 1 connection: MB | 22 / 23 | 35 / 35 | 127 / 146 | 211 / 253 | 452 / 456 | 408 / 409 | 34 / 75 |
| login, 1 connection: ms | 1.7 / 9.4 | 0.8 / 1.3 | 0.7 / 2.7 | 1.2 / 5.6 | 0.9 / 1.2 | 0.5 / 1.0 | 1.2 / 2.2 |
| login, 1 connection: CPU µs (cores) | 222 (1.6) | 145 (3.0) | 255 (4.1) | 461 (5.4) | 177 (3.2) | 116 (3.6) | 210 (2.7) |
| login, 1 connection: MB | 25 / 25 | 35 / 36 | 113 / 130 | 340 / 445 | 452 / 453 | 418 / 421 | 32 / 75 |
| articles, 8 connections: ms | 2.9 / 7.8 | 2.5 / 5.2 | 1.4 / 5.5 | 1.5 / 9.9 | 0.7 / 2.0 | 0.9 / 2.0 | 0.9 / 3.1 |
| articles, 8 connections: CPU µs (cores) | 796 (4.0) | 592 (3.5) | 574 (5.1) | 699 (5.2) | 330 (6.5) | 293 (5.2) | 429 (6.4) |
| articles, 8 connections: MB | 24 / 26 | 37 / 40 | 138 / 150 | 349 / 471 | 468 / 471 | 407 / 418 | 59 / 85 |
| article, 8 connections: ms | 0.8 / 2.2 | 0.5 / 1.2 | 0.7 / 3.1 | 1.1 / 7.1 | 0.4 / 1.1 | 0.5 / 1.1 | 0.5 / 2.6 |
| article, 8 connections: CPU µs (cores) | 285 (4.9) | 233 (7.3) | 298 (4.6) | 430 (5.5) | 166 (6.2) | 169 (5.1) | 224 (6.1) |
| article, 8 connections: MB | 25 / 26 | 36 / 39 | 135 / 150 | 328 / 366 | 463 / 465 | 414 / 419 | 95 / 135 |
| login, 8 connections: ms | 0.4 / 1.1 | 0.3 / 1.3 | 0.6 / 3.0 | 0.9 / 7.1 | 0.3 / 0.8 | 0.3 / 0.8 | 0.4 / 1.6 |
| login, 8 connections: CPU µs (cores) | 140 (5.3) | 121 (6.1) | 253 (4.4) | 358 (5.4) | 106 (5.5) | 114 (5.1) | 158 (5.7) |
| login, 8 connections: MB | 25 / 26 | 37 / 39 | 120 / 135 | 343 / 394 | 460 / 461 | 411 / 411 | 57 / 85 |

- **With one connection the port is slowest**, and so is the original Go program. It keeps only 1.4 to 1.6 of its eight threads busy, and it answers *more* requests on one thread than on eight. Most of the loss comes from handing the connection from thread to thread and from frequent garbage collection, as the [steps of the tuning](#the-tuned-version-of-gokt) show. It is not the generated code.
- **The slowest requests improve most.** With one connection the 99th percentile of the port is 9 to 53 ms, of gokt tuned 1 to 11.
- **With eight connections the port is 3.9 to 5.4 times faster than with one.** For a service with SQLite, several connections for reading are the first thing to do, before any tuning.
- **Ktor on Kotlin/Native has two speeds for the list.** With one connection its eight runs are spread between 2,286 and 4,550 requests per second, and in memory between 2,591 and 4,784, most of them near one of the two ends. The median is no reliable value there.

### Writing

New articles, in memory, one connection, eight threads:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM |
|---|---:|---:|---:|---:|---:|---:|---:|
| requests per second | 1,420 | 3,022 | 3,550 | 6,004 | 3,572 | 4,620 | 3,113 |
| latency p50 / p99, ms | 8.1 / 47.8 | 5.0 / 9.9 | 4.4 / 6.8 | 2.5 / 6.5 | 4.6 / 5.0 | 3.5 / 4.2 | 5.1 / 7.5 |
| CPU µs per request (cores) | 922 (1.3) | 483 (1.5) | 739 (2.6) | 602 (3.6) | 573 (2.0) | 397 (1.8) | 691 (2.1) |
| memory mean / highest, MB | 27 / 30 | 42 / 46 | 113 / 132 | 204 / 219 | 465 / 470 | 438 / 468 | 58 / 77 |

SQLite matters most here: with SQLite in C the port writes 68 % more, and gokt tuned twice as much, 6,229 per second.

### Without the database

gokt tuned is left out, because it differs only with a database.

| Requests per second | gokt | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | original |
|---|---:|---:|---:|---:|---:|---:|---:|
| refused, 8 threads | 79,823 | 17,514 | 14,979 | 63,019 | 54,412 | 43,234 | 99,726 |
| invalid, 8 threads | 77,870 | 15,516 | 10,726 | 58,868 | 43,540 | 39,400 | 89,515 |
| health, 8 threads | 137,615 | 24,174 | 18,596 | 77,086 | 78,347 | 50,961 | 135,098 |
| refused, 1 thread | 22,201 | 5,744 | 4,334 | 17,902 | 22,724 | 10,085 | 28,894 |
| invalid, 1 thread | 21,656 | 5,450 | 2,828 | 17,339 | 16,296 | 9,319 | 25,867 |
| health, 1 thread | 42,902 | 8,582 | 5,707 | 23,806 | 38,650 | 14,525 | 41,754 |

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
    x-axis ["gokt", "Native", "Native, Ktor", "jar", "jar, Ktor", "GraalVM", "original"]
    y-axis "requests per second" 0 --> 110000
    bar [79823, 17514, 14979, 63019, 54412, 43234, 99726]
```

CPU time per request in microseconds, with the cores in use:

| | gokt | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM | original |
|---|---:|---:|---:|---:|---:|---:|---:|
| refused, 8 threads | 75 (6.0) | 252 (4.4) | 358 (5.3) | 79 (5.0) | 90 (4.9) | 124 (5.3) | 59 (5.8) |
| invalid, 8 threads | 77 (6.0) | 266 (4.1) | 518 (5.5) | 87 (5.1) | 115 (5.0) | 140 (5.5) | 66 (5.9) |
| health, 8 threads | 38 (5.2) | 171 (4.1) | 269 (5.0) | 59 (4.6) | 60 (4.7) | 96 (4.9) | 39 (5.2) |
| refused, 1 thread | 39 (0.9) | 166 (1.0) | 222 (1.0) | 49 (0.9) | 39 (0.9) | 92 (0.9) | 29 (0.8) |
| invalid, 1 thread | 40 (0.9) | 175 (0.9) | 342 (1.0) | 51 (0.9) | 56 (0.9) | 100 (0.9) | 33 (0.8) |
| health, 1 thread | 18 (0.8) | 109 (0.9) | 167 (0.9) | 35 (0.8) | 21 (0.8) | 61 (0.9) | 19 (0.8) |

- gokt is ahead of all Kotlin programs. The servers differ, so this is no statement about the compilers alone.
- `health` is as fast as in the original. `refused` and `invalid` reach 80 to 87 % of the original, which answers them without an exception; in gokt they are a Go panic that is caught.

### The same on one core

Requests per second:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM |
|---|---:|---:|---:|---:|---:|---:|---:|
| articles, in memory | 2,130 | 2,240 | 2,241 | 1,836 | 4,892 | 4,645 | 3,349 |
| articles, file, 1 connection | 2,345 | 2,470 | 2,202 | 1,807 | 4,888 | 4,552 | 3,286 |
| articles, file, 8 connections | 2,351 | 2,468 | 2,533 | 2,131 | 4,794 | 4,538 | 3,274 |
| article, in memory | 6,259 | 6,999 | 3,973 | 2,800 | 9,577 | 8,888 | 5,831 |
| article, file, 1 connection | 6,041 | 6,668 | 3,768 | 2,764 | 9,023 | 8,533 | 5,816 |
| article, file, 8 connections | 6,078 | 6,662 | 4,688 | 3,502 | 9,227 | 8,795 | 6,064 |
| login, in memory | 11,985 | 12,813 | 5,459 | 3,784 | 15,106 | 17,609 | 9,189 |
| login, file, 1 connection | 11,332 | 12,129 | 5,407 | 3,565 | 14,234 | 16,108 | 8,720 |
| login, file, 8 connections | 11,316 | 12,112 | 5,642 | 4,165 | 14,617 | 16,328 | 8,904 |

The jars lead here. The port is ahead of both Kotlin/Native programs on one article and the login, and about level with them on the list.

### CPU and memory at 500 requests per second

One article, in memory, eight threads. All programs keep up:

| | gokt | gokt tuned | Kotlin/Native | Kotlin/Native, Ktor | jar | jar, Ktor | GraalVM |
|---|---:|---:|---:|---:|---:|---:|---:|
| latency p50 / p99, ms | 0.4 / 0.6 | 0.4 / 0.5 | 0.4 / 0.7 | 0.5 / 0.8 | 0.3 / 0.6 | 0.4 / 0.8 | 0.4 / 0.6 |
| CPU µs per request (cores) | 466 (0.2) | 392 (0.2) | 408 (0.2) | 578 (0.3) | 490 (0.2) | 412 (0.2) | 464 (0.2) |
| memory mean / highest, MB | 22 / 22 | 32 / 33 | 35 / 47 | 52 / 66 | 363 / 380 | 239 / 243 | 74 / 74 |

At an everyday load nobody notices a difference in speed. What remains is memory.

### Builds

Taken on 30 December 2026 with gokt 0.22.3-alpha; the Ktor programs were not measured. Each in a new container with 8 threads and 8 GB, downloads present, no network, three runs. "Cold" starts from the sources only: nothing built, no daemon, an empty Go build cache. "Change" is another text in one handler. gokt means `gokt build` and `go build`. The time of GraalVM includes the jar that it starts from.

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
  xyChart:
    width: 900
    height: 440
  themeVariables:
    xyChart:
      plotColorPalette: "#2F6DB0"
---
xychart-beta
    title "Memory under load"
    x-axis ["gokt", "gokt tuned", "Native", "Native, Ktor", "jar", "jar, Ktor", "GraalVM"]
    y-axis "MB" 0 --> 500
    bar [25, 36, 135, 328, 463, 414, 95]
```

- Resident memory is not the whole story for a container limit, but it is the same measure for all. The jars take what the machine offers: their heap may grow to a quarter of the 32 GB.
- Ktor on Kotlin/Native needs the most when it has only one core, up to 935 MB.

### What to keep in mind

- The clients ran on the same machine as the server, on cores of their own. They never used more than 4.9 of their 8 threads.
- Kotlin/Native with the hand-written server serves at most 960 connections of clients at a time; the load used 16.

### What this says about each platform

- **gokt:** its limits here are those of Go's libraries, one connection shared by many goroutines and SQLite translated from C, and of Go's default for the garbage collector. All three can be changed in the program.
- **The jar** has the best compiler for long-running code, and it shows in the CPU time: with a database both jars need the least per request at full load. They pay with memory and start-up time.
- **GraalVM** is the middle: it starts almost like gokt, reaches 70 to 76 % of the jar with eight connections and needs a fifth to an eighth of its memory. Every change costs almost a complete build.
- **Kotlin/Native** does well with one connection and stays behind with several. On requests without a database it is the slowest by far, with the hand-written server and with Ktor.
