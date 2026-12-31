# gokt-realworld

The [RealWorld "Conduit"](https://github.com/gothinkster/realworld) JSON API written in Kotlin for gokt, a compiler that turns Kotlin source code into Go: a port of [raeperd/realworld.go](https://github.com/raeperd/realworld.go) (MIT) with `net/http`, `database/sql`, SQLite and JWT. It tries to show a web service on the ordinary Go libraries, with the SQL and the error handling written in Kotlin.

## Run and test

Needs Go 1.26 or newer, JDK 25 and the compiler `gokt`.

```bash
gokt build && go build -o build/gokt-realworld ./gen/cmd/goktrealworld
build/gokt-realworld -port 8080          # flags as the original: -port, -jwt-secret, -db (empty = in memory)
gokt test                                # the handlers in process, on an in-memory database
acceptance/run.sh build/gokt-realworld   # needs sqlite3
scripts/build.sh                         # this server and the original into build/
scripts/bench.sh                         # tools/loadgen against both (idle machine)
```

The [acceptance data](acceptance/README.md) holds 27 scenarios with 1562 HTTP responses recorded from the original: a user story, accounts, hostile requests, the protocol, concurrent clients and the command line. The port passes 26 and differs in one, see [acceptance/RESULT.md](acceptance/RESULT.md).

## Kotlin and the Go it becomes

The queries of sqlc are Kotlin functions (`sqlite/Queries.kt`):

```kotlin
fun getAllTags(): List<String> =
    tx.queryAll(ctx, "SELECT name FROM tags ORDER BY name") {
        var name = ""
        scan(ptr(name))
        name
    }
```

```go
func (q *Queries) GetAllTags() []string {
	rows := rt.NonNil(rt.Must(q.tx.QueryContext(q.ctx, "SELECT name FROM tags ORDER BY name")), "sql.Tx.QueryContext")
	out := []string{}
	defer rows.Close()
	for rows.Next() {
		name := ""
		rt.Check(rows.Scan(&name))
		out = append(out, name)
	}
	rt.Check(rows.Err())
	return out
}
```

A handler throws, and one `guarded(w) { }` writes the response. A throw is a panic in Go:

```kotlin
fun apiError(status: Int, message: String): Nothing = throw ApiException(status, listOf(message))
```

```go
func ApiError(status int, message string) {
	panic(NewApiException(status, []string{message}))
}
```

## Lines of code

Without blank lines and comments, counted by `scripts/loc.sh` (run `scripts/fetch-reference.sh` first). Tests, the schema, the OpenAPI file and the load generator are left out.

| | original Go and SQL | Kotlin | generated Go |
|---|---:|---:|---:|
| handlers, main, auth | 1909 | 778 | 1640 |
| queries and transactions (`query.sql` / `sqlite/`) | 135 | 328 | 564 |
| total | 2044 | 1106 | 2204 |

The original also has 952 lines of Go that sqlc generates from `query.sql`.

## Numbers

<!-- numbers -->
`RUNS=4 DURATION=6s scripts/bench.sh`, original and port in turns on a Ryzen 7 3700X (8 cores, 16 threads), Linux, Go 1.27. The ranges are the lowest and the highest run, with typical machine noise. Speed of the port: above 1 the port is faster, below 1 the original.

| Request | realworld.go | gokt-realworld | Speed of the port | p50, original / port | p99, original / port |
|---|---:|---:|---:|---:|---:|
| list of articles | 1,363 to 1,441/s | 1,260 to 1,367/s | 0.91 to 1.00 | 10.4 / 8.7 ms | 29 / 54 ms |
| one article | 3,460 to 3,643/s | 3,785 to 3,904/s | 1.07 to 1.09 | 4.2 / 3.0 ms | 10 / 18 ms |
| login | 7,292 to 7,927/s | 7,464 to 8,138/s | 0.95 to 1.12 | 1.5 / 1.5 ms | 9 / 9 ms |

16 clients, SQLite in memory. Both stripped programs have 11 MiB.
<!-- /numbers -->

See the [overview](../README.md) for all projects.

## Differences and limits

- One known difference on the wire: for `{"user": 5}` both answer 400, and the message names the Go type of the field, an anonymous struct in the original and a named class in the port.
- `REALWORLD_CONNECTIONS=N` is not in the original: N connections to a database file in WAL mode, for the measurements of [realworld-kmp](../realworld-kmp/). Without it there is one connection, as in the original.
- **A client that leaves cannot break the database.** In the original it cancels its query, and at a bad moment Go then closes the connection: a database in memory is lost, and every later request fails with "no such table". Here a transaction that has begun is finished, and only a request that still waits for a connection is dropped ([Transactions.kt](src/main/kotlin/sqlite/Transactions.kt)).
- With several connections (`REALWORLD_CONNECTIONS`), a transaction that writes takes the write lock when it begins (`BEGIN IMMEDIATE`). Otherwise SQLite refuses some of several concurrent edits with "database is locked".
- `python3 repro.py edits|leavers <program>` tests both. They depend on timing, so repeat a run before trusting "no fault seen".
- Handlers run their reads in one transaction, where the original sends many of them one statement at a time. This costs a begin and a commit per request and holds the single connection longer.
- An error response is a panic that `guarded` recovers, where the original returns early.
- The generated Go is longer than the original's hand written Go and SQL: closures for blocks, checks for failing calls, and constructors.
- Quirks of the original are kept: an empty title sets the slug to `""`, a file database cannot be opened a second time, the user endpoints answer without the `{"user": ..}` wrapper, and a token without `exp` is valid.

## Licences

The port is derived from realworld.go and carries its licence, [LICENSE-realworld.go.txt](LICENSE-realworld.go.txt). `src/main/resources/schema.sql` and `openapi.yaml` are files of the original, embedded unchanged.
