package sqlite

import go.context.Context
import go.context.withoutCancel
import go.database.sql.DB
import gokotlin.concurrent.onDone
import gokotlin.sql.transaction

/**
 * Runs the transactions of the requests on [workers] goroutines of its own, one for each connection to SQLite.
 *
 * With one connection, database/sql hands the connection from one waiting request to the next, and each time Go has to wake a goroutine, often on
 * another thread. Here the requests hand over their work instead: the goroutine that has the connection goes on with the next transaction at once.
 *
 * With `workers = 0` a transaction runs on the goroutine of its request, as in gokt-realworld; the measurements use it to tell the two changes apart.
 */
class Database(private val db: DB, private val workers: Int) {
    private val jobs = Chan<() -> Unit>()

    init {
        repeat(workers) {
            go { for (job in jobs) job() }
        }
    }

    /** Runs [block] in a transaction and returns its result, or throws what it throws. A request whose client leaves while it waits gives up its place. */
    fun <T> transaction(ctx: Context, block: (Queries) -> T): T {
        if (workers == 0) return execute(ctx, block)
        val done = Chan<Result<T>>(1)
        val job = { done.send(runCatching { execute(ctx, block) }) }
        select {
            onSend(jobs, job) {}
            onDone(ctx) { throw ctx.err()!! }
        }
        return done.receive().getOrThrow()
    }

    /**
     * The transaction has the context of the request, so it is rolled back when the client leaves. The statements have it without its cancellation:
     * modernc.org/sqlite starts a goroutine for every statement that can be cancelled. A running statement is finished, which takes well under a millisecond here.
     */
    private fun <T> execute(ctx: Context, block: (Queries) -> T): T =
        db.transaction(ctx) { block(Queries(this, withoutCancel(ctx))) }
}
