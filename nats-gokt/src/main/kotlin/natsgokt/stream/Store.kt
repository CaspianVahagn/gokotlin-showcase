@file:GoBlankImport("modernc.org/sqlite")

package natsgokt.stream

import go.context.Context
import go.database.sql.DB
import go.database.sql.Stmt
import go.database.sql.open
import go.time.newTimer
import gokotlin.concurrent.onDone
import gokotlin.GoBlankImport
import gokotlin.sql.*
import natsgokt.config.StoreOptions

/**
 * The schema as a versioned list: entry `i` takes a file from `PRAGMA user_version` i to i + 1, in one transaction. Never edit an
 * entry that was released; append one.
 */
val MIGRATIONS: List<String> = listOf(
    """
    CREATE TABLE streams (name TEXT PRIMARY KEY, config TEXT NOT NULL, last_seq INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE messages (
        stream TEXT NOT NULL, seq INTEGER NOT NULL, subject TEXT NOT NULL, header_size INTEGER NOT NULL,
        data BLOB NOT NULL, ts INTEGER NOT NULL, PRIMARY KEY (stream, seq)
    ) WITHOUT ROWID;
    CREATE INDEX messages_by_time ON messages (stream, ts);
    CREATE TABLE consumers (
        stream TEXT NOT NULL, name TEXT NOT NULL, config TEXT NOT NULL,
        next_seq INTEGER NOT NULL, ack_floor INTEGER NOT NULL, PRIMARY KEY (stream, name)
    );
    CREATE TABLE acks (stream TEXT NOT NULL, consumer TEXT NOT NULL, seq INTEGER NOT NULL, PRIMARY KEY (stream, consumer, seq)) WITHOUT ROWID;
    """,
)

/** Opens [path] in WAL mode (readers never wait for the writer) and brings its schema up to date. */
fun openStore(path: String): DB {
    val db = open("sqlite", "file:$path?_pragma=journal_mode(WAL)&_pragma=synchronous(NORMAL)&_pragma=busy_timeout(5000)")
    migrate(db)
    return db
}

/** Runs the [MIGRATIONS] the file has not had yet. */
fun migrate(db: DB) {
    val version = db.queryValue<Long>("PRAGMA user_version").toInt()
    for (i in version until MIGRATIONS.size) {
        db.transaction {
            exec(MIGRATIONS[i])
            exec("PRAGMA user_version = ${i + 1}")
        }
    }
}

private const val INSERT_MESSAGE = "INSERT INTO messages (stream, seq, subject, header_size, data, ts) VALUES (?, ?, ?, ?, ?, ?)"
private const val INSERT_ACK = "INSERT OR IGNORE INTO acks (stream, consumer, seq) VALUES (?, ?, ?)"

/** A write for the [StoreWriter]. */
sealed interface StoreOp

/** A captured message; [reply] gets the `PubAck` once it is committed. */
class Append(
    val stream: Stream,
    val seq: Long,
    val subject: String,
    val headerSize: Int,
    val data: ByteArray,
    val ts: Long,
    val reply: ByteArray?,
) : StoreOp

/** [seq] was acknowledged (or terminated) by [consumer]. */
class Acked(val consumer: Consumer, val seq: Long) : StoreOp

/** Store the position of [consumer] (next sequence, ack floor) as it is at commit time. */
class SavePosition(val consumer: Consumer) : StoreOp

/** Retention by age: messages of [stream] older than [before] (Unix nanos) go. */
class Expire(val stream: Stream, val before: Long) : StoreOp

/** Called by the writer goroutine after each commit, with the ops of that transaction (or with the error that rolled it back). */
interface CommitListener {
    fun committed(batch: List<StoreOp>)

    fun failed(batch: List<StoreOp>, error: GoError)
}

/**
 * The only goroutine that writes to the file: it collects ops for up to batchDelay or batchSize ops and commits them in one
 * transaction, so a burst of publishes costs one fsync-free WAL commit instead of one per message.
 */
class StoreWriter(private val db: DB, private val options: StoreOptions, private val listener: CommitListener) {
    private val ops = Chan<StoreOp>(options.batchSize * 4)
    private val stopped = Chan<Unit>()

    /** Queues [op]; false when the writer has stopped (the server is shutting down). Blocks while the queue is full. */
    fun submit(op: StoreOp): Boolean {
        var accepted = false
        select {
            onReceive(stopped) { }
            onSend(ops, op) { accepted = true }
        }
        return accepted
    }

    /** Commits until [ctx] is done, then commits what is queued and returns. */
    fun run(ctx: Context) {
        val batch = mutableListOf<StoreOp>()
        try {
            var stopping = false
            while (!stopping) {
                select {
                    onReceive(ops) { batch.add(it) }
                    onDone(ctx) { stopping = true }
                }
                if (!stopping) collect(batch)
                if (stopping) drainQueued(batch)
                if (batch.isNotEmpty()) commit(batch.toList())
                batch.clear()
            }
        } finally {
            stopped.close()
        }
    }

    /** More ops for the open batch, until it is full or batchDelay has passed since its first op. */
    private fun collect(batch: MutableList<StoreOp>) {
        val timer = newTimer(options.batchDelay)
        try {
            var due = false
            while (!due && batch.size < options.batchSize) {
                select {
                    onReceive(ops) { batch.add(it) }
                    onReceive(timer.c) { due = true }
                }
            }
        } finally {
            timer.stop()
        }
    }

    private fun drainQueued(batch: MutableList<StoreOp>) {
        var empty = false
        while (!empty) {
            select {
                onReceive(ops) { batch.add(it) }
                default { empty = true }
            }
        }
    }

    private fun commit(batch: List<StoreOp>) {
        try {
            db.transaction {
                // the streams of the batch with the highest sequence of each (a later sequence is in a later batch)
                val streams = mutableListOf<Stream>()
                val lastSeqs = mutableListOf<Long>()
                val consumers = mutableListOf<Consumer>()
                // prepared once for the transaction (which closes them), when an op first needs them
                var insertMessage: Stmt? = null
                var insertAck: Stmt? = null
                for (op in batch) {
                    when (op) {
                        is Append -> {
                            val insert = insertMessage ?: prepare(INSERT_MESSAGE).also { insertMessage = it }
                            insert.exec(op.stream.name, op.seq, op.subject, op.headerSize, op.data, op.ts)
                            val i = streams.indexOf(op.stream)
                            if (i < 0) {
                                streams.add(op.stream)
                                lastSeqs.add(op.seq)
                            } else if (op.seq > lastSeqs[i]) {
                                lastSeqs[i] = op.seq
                            }
                        }
                        is Acked -> {
                            val insert = insertAck ?: prepare(INSERT_ACK).also { insertAck = it }
                            insert.exec(op.consumer.stream.name, op.consumer.name, op.seq)
                            if (op.consumer !in consumers) consumers.add(op.consumer)
                        }
                        is SavePosition -> if (op.consumer !in consumers) consumers.add(op.consumer)
                        is Expire -> exec("DELETE FROM messages WHERE stream = ? AND ts < ?", op.stream.name, op.before)
                    }
                }
                for ((i, s) in streams.withIndex()) {
                    exec("UPDATE streams SET last_seq = ? WHERE name = ?", lastSeqs[i], s.name)
                    applyRetention(s, lastSeqs[i])
                }
                for (c in consumers) {
                    val (next, floor) = c.position()
                    exec("UPDATE consumers SET next_seq = ?, ack_floor = ? WHERE stream = ? AND name = ?", next, floor, c.stream.name, c.name)
                    exec("DELETE FROM acks WHERE stream = ? AND consumer = ? AND seq <= ?", c.stream.name, c.name, floor)
                }
            }
        } catch (e: GoError) {
            listener.failed(batch, e)
            return
        }
        listener.committed(batch)
    }

    /** maxMsgs and maxBytes: the oldest messages go first. */
    private fun go.database.sql.Tx.applyRetention(s: Stream, lastSeq: Long) {
        val config = s.config
        if (config.maxMsgs > 0) {
            exec("DELETE FROM messages WHERE stream = ? AND seq <= ?", s.name, lastSeq - config.maxMsgs)
        }
        if (config.maxBytes.bytes > 0) {
            // the newest messages whose running size stays within maxBytes survive
            exec(
                """
                DELETE FROM messages WHERE stream = ?1 AND seq <= (
                    SELECT COALESCE(MAX(seq), 0) FROM (
                        SELECT seq, SUM(length(data)) OVER (ORDER BY seq DESC) AS total FROM messages WHERE stream = ?1
                    ) WHERE total > ?2
                )
                """,
                s.name, config.maxBytes.bytes,
            )
        }
    }
}
