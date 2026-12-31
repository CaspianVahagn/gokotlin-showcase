package conduit.sqlite

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_EXRESCODE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_URI
import conduit.text
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndUpdate
import kotlin.concurrent.atomics.update

/** An error of the database with the text that the Go driver gives it. */
class DatabaseException(message: String) : Exception(message)

/** The SQLite connections that the requests share, one transaction at a time on each; normally one connection. */
@OptIn(ExperimentalAtomicApi::class)
class Database private constructor(private val connections: List<Connection>) {
    /** The free connections as a stack: the one used last comes first, as in the pool of database/sql. */
    private class Free(val connection: Connection, val next: Free?)

    private val free = AtomicReference(connections.fold(null as Free?) { next, connection -> Free(connection, next) })
    private val permits = Semaphore(connections.size)

    /**
     * Runs [block] in a transaction that may write: committed when it returns, rolled back when it throws. It takes the write lock at once:
     * SQLite waits for it there, but may refuse a transaction that has read before with "database is locked".
     */
    suspend fun <T> transaction(block: Queries.() -> T): T = run("BEGIN IMMEDIATE", block)

    /** The same for a [block] that only reads; it waits for no writer. */
    suspend fun <T> readTransaction(block: Queries.() -> T): T = run("BEGIN", block)

    private suspend fun <T> run(begin: String, block: Queries.() -> T): T = permits.withPermit {
        val connection = free.fetchAndUpdate { it!!.next }!!.connection // there is one for every permit
        try {
            connection.transaction(begin, block)
        } finally {
            free.update { Free(connection, it) }
        }
    }

    /** Runs a script of several statements. */
    fun executeScript(sql: String) {
        for (statement in splitStatements(sql)) connections.first().execute(statement)
    }

    fun close() = connections.forEach { it.close() }

    companion object {
        private val settings = listOf("foreign_keys=ON", "synchronous=NORMAL", "busy_timeout=5000", "cache_size=-2000", "mmap_size=0")

        /**
         * Opens the file, or a database in memory for an empty [path], with foreign keys on.
         *
         * [connections] is the variable `REALWORLD_CONNECTIONS=N`, for measurements: N connections to a database file in WAL mode, all with
         * the same settings, so that several requests can read at once. gokt-realworld does the same.
         */
        fun open(path: String, connections: String = ""): Database {
            if (connections.isEmpty()) return Database(listOf(Connection.open(path).also { it.execute("PRAGMA foreign_keys=ON") }))
            val n = connections.toIntOrNull()?.takeIf { it > 0 }
                ?: throw IllegalArgumentException("REALWORLD_CONNECTIONS is not a number of connections: $connections")
            val opened = List(n) { Connection.open(path) }
            val journal = opened.first().first("PRAGMA journal_mode=WAL") { text(0) }
            if (n > 1 && journal != "wal") throw IllegalArgumentException("REALWORLD_CONNECTIONS=$n needs a database file")
            for (connection in opened) for (setting in settings) connection.execute("PRAGMA $setting")
            return Database(opened)
        }
    }
}

/** One SQLite connection, for one caller at a time. */
class Connection private constructor(private val connection: SQLiteConnection) {
    fun <T> transaction(begin: String, block: Queries.() -> T): T {
        execute(begin)
        val result = try {
            Queries(this).block()
        } catch (e: Throwable) {
            try { execute("ROLLBACK") } catch (_: DatabaseException) {} // SQLite has rolled back itself
            throw e
        }
        execute("COMMIT")
        return result
    }

    /** Runs one statement without a result. */
    fun execute(sql: String, vararg args: Any?) = translated {
        connection.prepare(sql).use { statement ->
            statement.bind(args)
            while (statement.step()) { /* the rows do not matter */ }
        }
    }

    fun <T> all(sql: String, vararg args: Any?, row: SQLiteStatement.() -> T): List<T> = translated {
        connection.prepare(sql).use { statement ->
            statement.bind(args)
            buildList { while (statement.step()) add(statement.row()) }
        }
    }

    /** The first row, or null. */
    fun <T : Any> firstOrNull(sql: String, vararg args: Any?, row: SQLiteStatement.() -> T): T? = translated {
        connection.prepare(sql).use { statement ->
            statement.bind(args)
            if (statement.step()) statement.row() else null
        }
    }

    fun <T : Any> first(sql: String, vararg args: Any?, row: SQLiteStatement.() -> T): T =
        firstOrNull(sql, *args, row = row) ?: throw DatabaseException("sql: no rows in result set")

    fun close() = connection.close()

    companion object {
        fun open(path: String): Connection {
            // the Go driver reads what follows a ? as its options
            val file = if (path.startsWith("file:") || path.indexOf('?') < 1) path else path.substringBefore('?')
            val flags = SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_FULLMUTEX or SQLITE_OPEN_URI or SQLITE_OPEN_EXRESCODE
            val connection = try {
                BundledSQLiteDriver().open(file.ifEmpty { ":memory:" }, flags)
            } catch (e: SQLiteException) {
                // the Go driver asks a connection that was not opened for its message, which is always "out of memory"
                throw DatabaseException("${errorText(14)}: out of memory (14)")
            }
            return Connection(connection)
        }
    }
}

private fun SQLiteStatement.bind(args: Array<out Any?>) = args.forEachIndexed { i, value ->
    when (value) {
        null -> bindNull(i + 1)
        is Long -> bindLong(i + 1, value)
        is String -> bindText(i + 1, value)
        else -> throw IllegalArgumentException("no SQL type for $value")
    }
}

private inline fun <T> translated(block: () -> T): T = try {
    block()
} catch (e: SQLiteException) {
    throw DatabaseException(driverMessage(e.message ?: ""))
}

private val androidxMessage = Regex("""Error code: (\d+), message: (.*)""", RegexOption.DOT_MATCHES_ALL)

/** `constraint failed: UNIQUE constraint failed: articles.slug (2067)`: the text of the code, the message, the extended code. */
internal fun driverMessage(message: String): String {
    val (code, detail) = androidxMessage.matchEntire(message)?.destructured ?: return message
    val text = errorText(code.toInt())
    val suffix = if (code.toInt() == 5) " (SQLITE_BUSY)" else ""
    return (if (detail == text) "$text ($code)" else "$text: $detail ($code)") + suffix
}

/** `sqlite3_errstr` for the errors that can occur here; the low byte of an extended code is the primary one. */
private fun errorText(code: Int): String = when (code and 0xFF) {
    1 -> "SQL logic error"
    5 -> "database is locked"
    6 -> "database table is locked"
    7 -> "out of memory"
    8 -> "attempt to write a readonly database"
    9 -> "interrupted"
    10 -> "disk I/O error"
    11 -> "database disk image is malformed"
    13 -> "database or disk is full"
    14 -> "unable to open database file"
    17 -> "database schema has changed"
    18 -> "string or blob too big"
    19 -> "constraint failed"
    20 -> "datatype mismatch"
    21 -> "bad parameter or other API misuse"
    26 -> "file is not a database"
    else -> "unknown error"
}

/** Statements end with `;` at the end of a line, triggers with `END;`. The driver runs only the first statement of a text. */
internal fun splitStatements(script: String): List<String> {
    val statements = mutableListOf<String>()
    val current = StringBuilder()
    for (line in script.lines()) {
        if (current.isEmpty() && (line.isBlank() || line.startsWith("--"))) continue
        current.append(line).append('\n')
        val ends = if (current.startsWith("CREATE TRIGGER")) line.trim() == "END;" else line.trimEnd().endsWith(';')
        if (ends) {
            statements += current.toString()
            current.clear()
        }
    }
    if (current.isNotBlank()) statements += current.toString()
    return statements
}
