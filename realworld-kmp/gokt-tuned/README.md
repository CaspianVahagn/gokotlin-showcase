# gokt-tuned

[gokt-realworld](../../gokt-realworld/) tuned for the measurements of this comparison. gokt-realworld stays the faithful port of the Go original; this copy changes how the requests use the database, and nothing else. It gives the same answers and passes the same acceptance test, 26 of 27 cases and one documented difference.

| Change | Why |
|---|---|
| Statements run without the cancellation of the request | `modernc.org/sqlite` starts a goroutine for every statement that can be cancelled. When a client leaves, its running statement is finished; the transaction is still rolled back |
| One goroutine per connection runs all transactions | With one connection, `database/sql` hands it from one waiting request to the next and wakes a goroutine each time. Here the requests queue for the goroutine that has the connection |

Both are in `src/main/kotlin/sqlite/Database.kt`. SQL, settings, JSON, tokens and log are the same, and every statement is still prepared anew, as in the other programs. `REALWORLD_QUEUE=off` in the environment leaves out the second change, to measure them one by one.

```bash
gokt build && go build -o build/gokt-tuned ./gen/cmd/goktrealworldtuned
../../gokt-realworld/acceptance/run.sh build/gokt-tuned
```
