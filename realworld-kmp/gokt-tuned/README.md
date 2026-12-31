# gokt-tuned

[gokt-realworld](../../gokt-realworld/) tuned for the measurements of this comparison. gokt-realworld stays the faithful port of the Go original; this copy changes how the requests use the database and how often Go collects garbage, and nothing else. It gives the same answers and passes the same acceptance test, 26 of 27 cases and one documented difference.

| Change | Why |
|---|---|
| `BEGIN` and `COMMIT` as statements, on a connection of their own, with a context that is never cancelled | With `database/sql`'s `Tx`, Go starts a goroutine for every transaction and every result, and `modernc.org/sqlite` one for every statement, so that they can be cancelled. The Kotlin Multiplatform programs do not cancel either, and neither does gokt-realworld since a [fault](../report.md#two-faults-found-afterwards) was fixed: a transaction that has begun is finished when its client leaves |
| One goroutine per connection runs all transactions | With one connection, `database/sql` hands it from one waiting request to the next and wakes a goroutine each time. Here the requests queue for the goroutine that has the connection |
| `GOGC` is 400 instead of 100 | The live heap is a few megabytes, so Go collects it all the time under load. This costs about 12 MB |

The first two are in `src/main/kotlin/sqlite/Database.kt`, the third is in `Main.kt`. SQL, settings, JSON, tokens and log are the same, and every statement is still prepared anew, as in the other programs. To measure the changes one by one, `REALWORLD_QUEUE=off` leaves out the second and `GOGC=100` the third.

[changes.md](changes.md) shows the code of every change next to the port and what it brings.

```bash
gokt build && go build -o build/gokt-tuned ./gen/cmd/goktrealworldtuned
../../gokt-realworld/acceptance/run.sh build/gokt-tuned
```
