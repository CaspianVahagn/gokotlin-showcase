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
import androidx.sqlite.execSQL
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An error of the database with the text that the Go driver gives it. */
class DatabaseException(message: String) : Exception(message)

/** One SQLite connection that the requests share, one transaction at a time. */
class Database private constructor(private val connection: SQLiteConnection) {
    private val turn = Mutex()

    /** Runs [block] in a transaction: committed when it returns, rolled back when it throws. */
    suspend fun <T> transaction(block: Queries.() -> T): T = turn.withLock {
        execute("BEGIN")
        val result = try {
            Queries(this).block()
        } catch (e: Throwable) {
            try { execute("ROLLBACK") } catch (_: DatabaseException) {} // SQLite has rolled back itself
            throw e
        }
        execute("COMMIT")
        result
    }

    /** Runs one statement without a result. */
    fun execute(sql: String, vararg args: Any?) = translated {
        connection.prepare(sql).use { statement ->
            statement.bind(args)
            while (statement.step()) { /* the rows do not matter */ }
        }
    }

    /** Runs a script of several statements. */
    fun executeScript(sql: String) {
        for (statement in splitStatements(sql)) execute(statement)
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
        /** Opens the file, or a database in memory for an empty [path], with foreign keys on. */
        fun open(path: String): Database {
            // the Go driver reads what follows a ? as its options
            val file = if (path.startsWith("file:") || path.indexOf('?') < 1) path else path.substringBefore('?')
            val flags = SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_FULLMUTEX or SQLITE_OPEN_URI or SQLITE_OPEN_EXRESCODE
            val connection = try {
                BundledSQLiteDriver().open(file.ifEmpty { ":memory:" }, flags)
            } catch (e: SQLiteException) {
                // the Go driver asks a connection that was not opened for its message, which is always "out of memory"
                throw DatabaseException("${errorText(14)}: out of memory (14)")
            }
            return Database(connection).also { it.execute("PRAGMA foreign_keys=ON") }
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
