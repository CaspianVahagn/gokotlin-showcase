# What gokt-tuned changes

Every difference between [gokt-realworld](../../gokt-realworld/) (the port) and gokt-tuned, so that the numbers in the [report](../report.md#the-tuned-version-of-gokt) can be judged by the code behind them. The SQL, the handlers' logic, JSON, tokens, log and routes are the same. gokt and the generated code get no special treatment: both projects are built with the same version and the same commands.

The complete difference, from the root of the repository:

```bash
git diff --no-index -w gokt-realworld/src/main realworld-kmp/gokt-tuned/src/main
```

## Overview

| Part | Port | Tuned | What changed |
|---|---|---|---|
| **database access** | `db.transaction` of gokt's library, on `database/sql` | [Database.kt](src/main/kotlin/sqlite/Database.kt), 45 lines of code | **new file: changes 1 and 2** |
| **start** | [Main.kt](../../gokt-realworld/src/main/kotlin/Main.kt) | [Main.kt](src/main/kotlin/Main.kt#L80-L81) | **change 3**, and [creating the `Database`](src/main/kotlin/Main.kt#L95-L97) |
| queries | [Queries.kt](../../gokt-realworld/src/main/kotlin/sqlite/Queries.kt) | [Queries.kt](src/main/kotlin/sqlite/Queries.kt) | `Conn` instead of `Tx`; the same SQL |
| handlers | [Article](../../gokt-realworld/src/main/kotlin/Article.kt), [Comment](../../gokt-realworld/src/main/kotlin/Comment.kt), [Profile](../../gokt-realworld/src/main/kotlin/Profile.kt), [Tag](../../gokt-realworld/src/main/kotlin/Tag.kt), [User](../../gokt-realworld/src/main/kotlin/User.kt) | [Article](src/main/kotlin/Article.kt), [Comment](src/main/kotlin/Comment.kt), [Profile](src/main/kotlin/Profile.kt), [Tag](src/main/kotlin/Tag.kt), [User](src/main/kotlin/User.kt) | the type of `db`, and how a transaction gets its `Queries` |
| tokens (`auth/`) | | | nothing |

All handlers change in the same way:

```kotlin
// port
val response = db.transaction(r.context()) {
    val queries = Queries(this, r.context())
    ...
}

// tuned
val response = db.transaction(r.context()) { queries ->
    ...
}
```

## Change 1: no extra work for cancelling

The port gives the context of the request to the transaction and to every query. When the client leaves, the query stops. To make that possible, `database/sql` starts a goroutine for each transaction and each result, and the SQLite driver one for each statement.

The tuned copy sends `BEGIN` and `COMMIT` itself, with a context that is never cancelled ([Database.kt, `execute`](src/main/kotlin/sqlite/Database.kt#L51-L64)):

```kotlin
private fun <T> execute(conn: Conn, block: (Queries) -> T): T {
    val ctx = background()
    conn.execContext(ctx, "BEGIN")
    var committed = false
    try {
        val result = block(Queries(conn, ctx))
        conn.execContext(ctx, "COMMIT")
        committed = true
        return result
    } finally {
        // the error is dropped: SQLite may have rolled back itself
        if (!committed) conn.execContextResult(ctx, "ROLLBACK")
    }
}
```

**In the Kotlin programs:** the same. [`Connection.transaction`](../src/commonMain/kotlin/conduit/sqlite/Database.kt) sends `BEGIN`, `COMMIT` and `ROLLBACK` as statements and never cancels.

## Change 2: a queue for each connection

In the port, each request takes the connection, uses it on its own goroutine and gives it back. The next request has to be woken first, often on another thread.

In the tuned copy each connection belongs to one goroutine. The requests hand over their work and wait for the result ([Database.kt, `init`](src/main/kotlin/sqlite/Database.kt#L18-L25) and [`transaction`](src/main/kotlin/sqlite/Database.kt#L28-L44)):

```kotlin
private val jobs = Chan<(Conn) -> Unit>()

init {
    repeat(workers) {
        val conn = db.conn(background())
        go { for (job in jobs) job(conn) }
    }
}

// in transaction():
val done = Chan<Result<T>>(1)
val job = { conn: Conn -> done.send(runCatching { execute(conn, block) }) }
select {
    onSend(jobs, job) {}
    onDone(ctx) { throw ctx.err()!! }
}
return done.receive().getOrThrow()
```

**In the Kotlin programs:** nothing like it. There, as in the port, a request waits for a free connection (with a `Semaphore`) and then runs its transaction itself, see [`Database.transaction`](../src/commonMain/kotlin/conduit/sqlite/Database.kt).

## Change 3: garbage collection less often

One line in [Main.kt](src/main/kotlin/Main.kt#L80-L81):

```kotlin
if (getenv("GOGC").isEmpty()) setGCPercent(400)
```

Go then starts collecting at a heap of 16 MB instead of 4 MB. It is a setting of the Go runtime, and `GOGC=400` in the environment does the same for the port without any change to the code.

**In the Kotlin programs:** the defaults, which are larger. Java begins with a heap of about 500 MB on the machine of the measurement.

## What each change brings

Requests per second against the step before, in percent, eight threads, database in a file:

| | articles, 1 connection | article, 1 | login, 1 | articles, 8 connections | article, 8 | login, 8 |
|---|---:|---:|---:|---:|---:|---:|
| 1: no extra work for cancelling | +5 | +2 | +4 | -6 | -18 | +40 |
| 2: a queue for each connection | +15 | +53 | +133 | +9 | +109 | -11 |
| 3: garbage collection less often | +62 | +46 | +20 | +14 | +5 | +6 |
| **all three** | **+95** | **+129** | **+191** | **+17** | **+80** | **+33** |

The gain of a step depends on the steps before it. In another order the single values would be different, the sum would not.

To repeat the steps with the same program:

| Step | Start with |
|---|---|
| change 1 only | `GOGC=100 REALWORLD_QUEUE=off` |
| changes 1 and 2 | `GOGC=100` |
| all three | nothing |

## Is that fair?

| Change | Evens out a difference to the Kotlin programs? | What the user of the service notices |
|---|---|---|
| 1: cancelling | **yes**, they do not cancel either | a query that has begun is finished although the client has left; a few milliseconds at most here |
| 2: queue | **no**, it is an optimisation that they did not get | nothing; a request whose client leaves while it waits gives up its place |
| 3: garbage collection | **partly**, their heaps are larger by default | about 12 MB more memory |

So the port against the Kotlin programs compares services that nobody has tuned. gokt-tuned shows what is possible with a new file of 45 lines, small edits in the handlers and queries, and one setting. A queue in the Kotlin programs could make them faster too; that was not tried.

**What was checked:** gokt-tuned gives the same answers as the port to all measured requests, with one and with eight connections, and passes the same acceptance test with the same result, 26 of 27 cases and one documented difference. With Go's race detector the test reports no data race.
