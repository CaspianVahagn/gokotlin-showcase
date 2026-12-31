package sqlite

import go.context.Context
import go.context.withoutCancel
import go.database.sql.DB
import gokotlin.sql.readTransaction
import gokotlin.sql.transaction

/*
 * The transactions of the requests. While a request waits for a connection it can be cancelled: if its client leaves, it gives up its place. A
 * transaction that has begun is finished. If it were cancelled, the driver would interrupt the query, and an interrupt that comes just as the query
 * ends makes database/sql close the connection. A database in memory is lost with it, and the settings of a connection to a file.
 */

/**
 * Runs [block] in a transaction that may write. With `_txlock=immediate` it takes the write lock when it begins, where SQLite waits for other writers
 * (`busy_timeout`). A transaction that reads first and wants the lock later may be refused at once with "database is locked".
 */
fun <T> DB.write(ctx: Context, block: (Queries) -> T): T {
    val conn = conn(ctx)
    try {
        val work = withoutCancel(ctx)
        return conn.transaction(work) { block(Queries(this, work)) }
    } finally {
        conn.close()
    }
}

/** Runs [block], which only reads, in a transaction. It waits for no writer. */
fun <T> DB.read(ctx: Context, block: (Queries) -> T): T {
    val conn = conn(ctx)
    try {
        val work = withoutCancel(ctx)
        return conn.readTransaction(work) { block(Queries(this, work)) }
    } finally {
        conn.close()
    }
}
