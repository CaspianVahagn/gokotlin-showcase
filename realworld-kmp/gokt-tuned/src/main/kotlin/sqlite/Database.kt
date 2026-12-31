package sqlite

import go.context.Context
import go.context.background
import go.database.sql.Conn
import go.database.sql.DB
import gokotlin.concurrent.onDone

/**
 * Runs the transactions of the requests on [workers] goroutines of its own, one for each connection to SQLite.
 *
 * With one connection, database/sql hands the connection from one waiting request to the next, and each time Go has to wake a goroutine, often on
 * another thread. Here the requests hand over their work instead: the goroutine that has the connection goes on with the next transaction at once.
 *
 * With `workers = 0` a transaction runs on the goroutine of its request; the measurements use it to tell the two changes apart.
 */
class Database(private val db: DB, private val workers: Int) {
    private val jobs = Chan<(Conn) -> Unit>()

    init {
        repeat(workers) {
            val conn = db.conn(background())
            go { for (job in jobs) job(conn) }
        }
    }

    /**
     * Runs [block] in a transaction that may write. It takes the write lock at once: SQLite waits for it there, but may refuse a transaction that has
     * read before with "database is locked".
     */
    fun <T> write(ctx: Context, block: (Queries) -> T): T = run(ctx, "BEGIN IMMEDIATE", block)

    /** Runs [block], which only reads, in a transaction; it waits for no writer. */
    fun <T> read(ctx: Context, block: (Queries) -> T): T = run(ctx, "BEGIN", block)

    /** Runs [block] in a transaction and returns its result, or throws what it throws. A request whose client leaves while it waits gives up its place. */
    private fun <T> run(ctx: Context, begin: String, block: (Queries) -> T): T {
        if (workers == 0) {
            val conn = db.conn(ctx)
            try {
                return execute(conn, begin, block)
            } finally {
                conn.close()
            }
        }
        val done = Chan<Result<T>>(1)
        val job = { conn: Conn -> done.send(runCatching { execute(conn, begin, block) }) }
        select {
            onSend(jobs, job) {}
            onDone(ctx) { throw ctx.err()!! }
        }
        return done.receive().getOrThrow()
    }

    /**
     * BEGIN and COMMIT as statements, and a context that is never cancelled. A `Tx` always has a context that can be cancelled: database/sql then starts a
     * goroutine for the transaction and one for every result, and modernc.org/sqlite one for every statement. So a transaction that has begun is
     * finished when its client leaves; that takes a few milliseconds at most here.
     */
    private fun <T> execute(conn: Conn, begin: String, block: (Queries) -> T): T {
        val ctx = background()
        conn.execContext(ctx, begin)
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
}
