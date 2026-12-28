@file:GoBlankImport("modernc.org/sqlite")

package mqqt.store

import go.database.sql.Conn
import go.database.sql.DB
import go.database.sql.Stmt
import go.context.background
import go.database.sql.open
import go.os.stderr
import gokotlin.GoBlankImport
import gokotlin.concurrent.AtomicLong
import gokotlin.sql.forEachRow
import gokotlin.sql.queryValue
import gokotlin.sql.transaction
import mqqt.codec.ByteCursor
import mqqt.codec.PacketId
import mqqt.codec.Properties
import mqqt.codec.PropertyContext
import mqqt.codec.Qos
import mqqt.codec.RetainHandling
import mqqt.codec.SubscriptionRequest
import mqqt.codec.readProperties
import mqqt.codec.writeProperties
import mqqt.session.Message
import mqqt.session.Outflight
import mqqt.session.Pending

/** The schema by version: each entry runs once, in order, in one transaction with the new `user_version`. */
private val migrations = listOf(
    """
    CREATE TABLE sessions (client_id TEXT PRIMARY KEY, expiry INTEGER NOT NULL, disconnected_at INTEGER NOT NULL);
    CREATE TABLE subscriptions (
        client_id TEXT NOT NULL, filter TEXT NOT NULL, qos INTEGER NOT NULL, no_local INTEGER NOT NULL,
        retain_as_published INTEGER NOT NULL, retain_handling INTEGER NOT NULL, identifier INTEGER,
        PRIMARY KEY (client_id, filter));
    CREATE TABLE inflight (
        client_id TEXT NOT NULL, packet_id INTEGER NOT NULL, ord INTEGER NOT NULL, qos INTEGER NOT NULL, retain INTEGER NOT NULL,
        released INTEGER NOT NULL, subscription_id INTEGER, topic TEXT NOT NULL, payload BLOB NOT NULL, message_qos INTEGER NOT NULL,
        message_retain INTEGER NOT NULL, origin TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER, properties BLOB,
        PRIMARY KEY (client_id, packet_id));
    CREATE TABLE queued (
        client_id TEXT NOT NULL, seq INTEGER NOT NULL, qos INTEGER NOT NULL, retain INTEGER NOT NULL, subscription_id INTEGER,
        topic TEXT NOT NULL, payload BLOB NOT NULL, message_qos INTEGER NOT NULL, message_retain INTEGER NOT NULL,
        origin TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER, properties BLOB,
        PRIMARY KEY (client_id, seq));
    CREATE TABLE qos2 (client_id TEXT NOT NULL, packet_id INTEGER NOT NULL, PRIMARY KEY (client_id, packet_id));
    CREATE TABLE retained (
        topic TEXT PRIMARY KEY, payload BLOB NOT NULL, qos INTEGER NOT NULL, origin TEXT NOT NULL, created_at INTEGER NOT NULL,
        expires_at INTEGER, properties BLOB);
    """,
)

/** One change for the writer goroutine; [Commit] answers on its channel when everything before it is committed. */
private sealed class Op {
    class SessionSaved(val r: SessionRecord) : Op()
    class SessionDeleted(val clientId: String) : Op()
    class SubscriptionSaved(val clientId: String, val s: SubscriptionRecord) : Op()
    class SubscriptionDeleted(val clientId: String, val filter: String) : Op()
    class InflightSaved(val clientId: String, val f: Outflight, val ord: Long) : Op()
    class InflightDeleted(val clientId: String, val id: Int) : Op()
    class Queued(val clientId: String, val p: Pending) : Op()
    class Dequeued(val clientId: String, val seq: Long) : Op()
    class Qos2Received(val clientId: String, val id: Int) : Op()
    class Qos2Released(val clientId: String, val id: Int) : Op()
    class RetainedSaved(val m: Message) : Op()
    class RetainedDeleted(val topic: String) : Op()
    class Commit(val signal: Chan<Boolean>, val failedBefore: Long) : Op()
}

private const val BATCH = 512

/** Opens (and migrates) the SQLite file at [path] in WAL mode. */
fun openSqliteStore(path: String): SqliteStore {
    val db = open("sqlite", "file:$path?_pragma=journal_mode(WAL)&_pragma=synchronous(NORMAL)&_pragma=busy_timeout(5000)")
    db.setMaxOpenConns(2) // the writer's connection, and one for the migrations and the loads
    migrate(db)
    return SqliteStore(db)
}

private fun migrate(db: DB) {
    val current = db.queryValue<Long>("PRAGMA user_version").toInt()
    for (v in current until migrations.size) {
        db.transaction {
            exec(migrations[v])
            exec("PRAGMA user_version = ${v + 1}")
        }
    }
}

/**
 * The writer's own connection and its statements, compiled once: a publisher that waits for each PUBACK makes a
 * transaction of one change, so preparing per transaction would compile the SQL for every message again. `BEGIN` and
 * `COMMIT` are statements of it too, in place of a `sql.Tx`, which wraps every prepared statement anew for each use.
 */
private class Writer(db: DB) {
    val conn: Conn = db.conn(background())
    val begin: Stmt = prepare("BEGIN")
    val commit: Stmt = prepare("COMMIT")
    val rollback: Stmt = prepare("ROLLBACK")
    val saveSession: Stmt = prepare(
        "INSERT INTO sessions (client_id, expiry, disconnected_at) VALUES (?, ?, ?) " +
            "ON CONFLICT (client_id) DO UPDATE SET expiry = excluded.expiry, disconnected_at = excluded.disconnected_at",
    )
    val deleteSession: List<Stmt> =
        listOf("sessions", "subscriptions", "inflight", "queued", "qos2").map { prepare("DELETE FROM $it WHERE client_id = ?") }
    val saveSubscription: Stmt = prepare("INSERT OR REPLACE INTO subscriptions VALUES (?, ?, ?, ?, ?, ?, ?)")
    val deleteSubscription: Stmt = prepare("DELETE FROM subscriptions WHERE client_id = ? AND filter = ?")
    val saveInflight: Stmt = prepare(
        "INSERT INTO inflight VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
            "ON CONFLICT (client_id, packet_id) DO UPDATE SET released = excluded.released",
    )
    val deleteInflight: Stmt = prepare("DELETE FROM inflight WHERE client_id = ? AND packet_id = ?")
    val saveQueued: Stmt = prepare("INSERT OR REPLACE INTO queued VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
    val deleteQueued: Stmt = prepare("DELETE FROM queued WHERE client_id = ? AND seq = ?")
    val saveQos2: Stmt = prepare("INSERT OR IGNORE INTO qos2 VALUES (?, ?)")
    val deleteQos2: Stmt = prepare("DELETE FROM qos2 WHERE client_id = ? AND packet_id = ?")
    val saveRetained: Stmt = prepare("INSERT OR REPLACE INTO retained VALUES (?, ?, ?, ?, ?, ?, ?)")
    val deleteRetained: Stmt = prepare("DELETE FROM retained WHERE topic = ?")

    private fun prepare(sql: String): Stmt = conn.prepareContext(background(), sql)
}

/**
 * The SQLite store: every write is queued for one writer goroutine, which commits what is queued in one transaction
 * (up to [BATCH] changes), so a burst of QoS 1 messages costs one commit, not one per message. After the commit it answers
 * the [awaitCommit] calls of that batch (group commit: the acks of every connection that waited go out together). A failed
 * transaction is reported on stderr and counted in [failures], and its waiters get `false`; the broker goes on (its state
 * is in memory, the store is its copy).
 */
class SqliteStore internal constructor(private val db: DB) : Store {
    private val writer = Writer(db)
    private val ops = Chan<Op>(4096)
    private val done = Chan<Unit>()
    private val ord = AtomicLong() // the order of in-flight messages (packet ids wrap around)
    val failures = AtomicLong()

    init {
        kotlin.go { writeLoop() }
    }

    override fun sessionSaved(r: SessionRecord) = ops.send(Op.SessionSaved(r))
    override fun sessionDeleted(clientId: String) = ops.send(Op.SessionDeleted(clientId))
    override fun subscriptionSaved(clientId: String, s: SubscriptionRecord) = ops.send(Op.SubscriptionSaved(clientId, s))
    override fun subscriptionDeleted(clientId: String, filter: String) = ops.send(Op.SubscriptionDeleted(clientId, filter))
    override fun inflightSaved(clientId: String, f: Outflight) = ops.send(Op.InflightSaved(clientId, f, ord.add(1)))
    override fun inflightDeleted(clientId: String, id: PacketId) = ops.send(Op.InflightDeleted(clientId, id.value))
    override fun queued(clientId: String, p: Pending) = ops.send(Op.Queued(clientId, p))
    override fun dequeued(clientId: String, seq: Long) = ops.send(Op.Dequeued(clientId, seq))
    override fun qos2Received(clientId: String, id: PacketId) = ops.send(Op.Qos2Received(clientId, id.value))
    override fun qos2Released(clientId: String, id: PacketId) = ops.send(Op.Qos2Released(clientId, id.value))
    override fun retainedSaved(m: Message) = ops.send(Op.RetainedSaved(m))
    override fun retainedDeleted(topic: String) = ops.send(Op.RetainedDeleted(topic))

    override val commitsLater: Boolean get() = true

    // the channel order is the order of the writes: a Commit queued after a goroutine's writes is in their batch or a later one
    override val failedCommits: Long get() = failures.load()

    override fun awaitCommit(signal: Chan<Boolean>, failedBefore: Long): Boolean {
        ops.send(Op.Commit(signal, failedBefore))
        return signal.receive()
    }

    override fun flush() {
        awaitCommit(Chan(1), failedCommits)
    }

    override fun close() {
        flush()
        ops.close()
        done.receive()
        writer.conn.closeResult()
        db.closeResult()
    }

    private fun writeLoop() {
        val batch = mutableListOf<Op>()
        try {
            while (true) {
                val (first, ok) = ops.receiveOk()
                if (!ok) break
                batch.add(first)
                while (batch.size < BATCH) {
                    select {
                        onReceiveOk(ops) { op, more -> if (more) batch.add(op) else break }
                        default { break }
                    }
                }
                commit(batch)
                val failed = failures.load()
                for (op in batch) if (op is Op.Commit) op.signal.send(failed == op.failedBefore) // capacity 1, one wait per caller: never blocks
                batch.clear()
            }
        } finally {
            done.close()
        }
    }

    /** Applies [batch] in one transaction; a failed one is rolled back and counted. A batch of [Op.Commit]s only needs none. */
    private fun commit(batch: List<Op>) {
        if (batch.all { it is Op.Commit }) return
        try {
            transaction(batch)
        } catch (e: GoError) {
            failures.add(1)
            stderr.writeString("gokt-mqqt: store: ${e.message}\n")
        }
    }

    private fun transaction(batch: List<Op>) {
        writer.begin.exec()
        var committed = false
        try {
            for (op in batch) apply(op)
            writer.commit.exec()
            committed = true
        } finally {
            if (!committed) writer.rollback.execResult()
        }
    }

    private fun apply(op: Op) {
        when (op) {
            is Op.SessionSaved -> writer.saveSession.exec(op.r.clientId, op.r.expiry, op.r.disconnectedAt)
            is Op.SessionDeleted -> for (delete in writer.deleteSession) delete.exec(op.clientId)
            is Op.SubscriptionSaved -> op.s.request.let { r ->
                writer.saveSubscription
                    .exec(op.clientId, r.filter, r.qos.code, r.noLocal, r.retainAsPublished, r.retainHandling.code, op.s.identifier)
            }
            is Op.SubscriptionDeleted -> writer.deleteSubscription.exec(op.clientId, op.filter)
            is Op.InflightSaved -> op.f.let { f ->
                val m = f.message
                writer.saveInflight.exec(
                    op.clientId, f.id.value, op.ord, f.qos.code, f.retain, f.released, f.subscriptionId, m.topic, m.payload,
                    m.qos.code, m.retain, m.origin, m.createdAt, m.expiresAt, m.properties.encoded(),
                )
            }
            is Op.InflightDeleted -> writer.deleteInflight.exec(op.clientId, op.id)
            is Op.Queued -> op.p.let { p ->
                val m = p.message
                writer.saveQueued.exec(
                    op.clientId, p.seq, p.qos.code, p.retain, p.subscriptionId, m.topic, m.payload, m.qos.code, m.retain,
                    m.origin, m.createdAt, m.expiresAt, m.properties.encoded(),
                )
            }
            is Op.Dequeued -> writer.deleteQueued.exec(op.clientId, op.seq)
            is Op.Qos2Received -> writer.saveQos2.exec(op.clientId, op.id)
            is Op.Qos2Released -> writer.deleteQos2.exec(op.clientId, op.id)
            is Op.RetainedSaved -> op.m.let { m ->
                writer.saveRetained
                    .exec(m.topic, m.payload, m.qos.code, m.origin, m.createdAt, m.expiresAt, m.properties.encoded())
            }
            is Op.RetainedDeleted -> writer.deleteRetained.exec(op.topic)
            is Op.Commit -> {}
        }
    }

    override fun load(): StoredState {
        flush()
        val records = mutableListOf<SessionRecord>()
        db.forEachRow("SELECT client_id, expiry, disconnected_at FROM sessions ORDER BY client_id") {
            var id = ""
            var expiry = 0L
            var at = 0L
            scan(ptr(id), ptr(expiry), ptr(at))
            records.add(SessionRecord(id, expiry, at))
        }
        val subs = mutableMapOf<String, MutableList<SubscriptionRecord>>()
        db.forEachRow("SELECT client_id, filter, qos, no_local, retain_as_published, retain_handling, identifier FROM subscriptions ORDER BY client_id, filter") {
            var id = ""
            var filter = ""
            var qos = 0
            var noLocal = false
            var rap = false
            var rh = 0
            var identifier: Long? = null
            scan(ptr(id), ptr(filter), ptr(qos), ptr(noLocal), ptr(rap), ptr(rh), ptr(identifier))
            val request = SubscriptionRequest(filter, Qos.of(qos) ?: Qos.AtMostOnce, noLocal, rap, RetainHandling.of(rh) ?: RetainHandling.SendOnSubscribe)
            subs.getOrPut(id) { mutableListOf() }.add(SubscriptionRecord(request, identifier?.toInt()))
        }
        val inflight = mutableMapOf<String, MutableList<Outflight>>()
        db.forEachRow(
            "SELECT client_id, packet_id, qos, retain, released, subscription_id, topic, payload, message_qos, message_retain, " +
                "origin, created_at, expires_at, properties FROM inflight ORDER BY client_id, ord",
        ) {
            var id = ""
            var packetId = 0
            var qos = 0
            var retain = false
            var released = false
            var subscriptionId: Long? = null
            val m = MessageRow()
            scan(ptr(id), ptr(packetId), ptr(qos), ptr(retain), ptr(released), ptr(subscriptionId), ptr(m.topic), ptr(m.payload),
                ptr(m.qos), ptr(m.retain), ptr(m.origin), ptr(m.createdAt), ptr(m.expiresAt), ptr(m.properties))
            val f = Outflight(PacketId(packetId), m.message(), Qos.of(qos) ?: Qos.AtLeastOnce, retain, subscriptionId?.toInt(), released)
            inflight.getOrPut(id) { mutableListOf() }.add(f)
        }
        val queued = mutableMapOf<String, MutableList<Pending>>()
        db.forEachRow(
            "SELECT client_id, seq, qos, retain, subscription_id, topic, payload, message_qos, message_retain, origin, created_at, " +
                "expires_at, properties FROM queued ORDER BY client_id, seq",
        ) {
            var id = ""
            var seq = 0L
            var qos = 0
            var retain = false
            var subscriptionId: Long? = null
            val m = MessageRow()
            scan(ptr(id), ptr(seq), ptr(qos), ptr(retain), ptr(subscriptionId), ptr(m.topic), ptr(m.payload), ptr(m.qos),
                ptr(m.retain), ptr(m.origin), ptr(m.createdAt), ptr(m.expiresAt), ptr(m.properties))
            queued.getOrPut(id) { mutableListOf() }.add(Pending(seq, m.message(), Qos.of(qos) ?: Qos.AtLeastOnce, retain, subscriptionId?.toInt()))
        }
        val qos2 = mutableMapOf<String, MutableList<Int>>()
        db.forEachRow("SELECT client_id, packet_id FROM qos2 ORDER BY client_id, packet_id") {
            var id = ""
            var packetId = 0
            scan(ptr(id), ptr(packetId))
            qos2.getOrPut(id) { mutableListOf() }.add(packetId)
        }
        val retained = mutableListOf<Message>()
        db.forEachRow("SELECT topic, payload, qos, origin, created_at, expires_at, properties FROM retained ORDER BY topic") {
            val m = MessageRow()
            m.retain = true
            scan(ptr(m.topic), ptr(m.payload), ptr(m.qos), ptr(m.origin), ptr(m.createdAt), ptr(m.expiresAt), ptr(m.properties))
            retained.add(m.message())
        }
        val sessions = records.map { r ->
            StoredSession(r, subs[r.clientId] ?: emptyList(), inflight[r.clientId] ?: emptyList(), queued[r.clientId] ?: emptyList(), qos2[r.clientId] ?: emptyList())
        }
        return StoredState(sessions, retained)
    }
}

/** The columns of a stored message, scanned in place. */
private class MessageRow {
    var topic = ""
    var payload = ByteArray(0)
    var qos = 0
    var retain = false
    var origin = ""
    var createdAt = 0L
    var expiresAt: Long? = null
    var properties: ByteArray? = null

    fun message(): Message =
        Message(topic, payload, Qos.of(qos) ?: Qos.AtMostOnce, retain, origin, createdAt, expiresAt, properties?.let { decodeProperties(it) })
}

/** The 5.0 property block of a message as the codec writes it (length first); `null` without properties. */
private fun Properties?.encoded(): ByteArray? {
    if (this == null) return null
    val b = ByteBuilder(64)
    b.writeProperties(this)
    return b.toByteArray()
}

private fun decodeProperties(bytes: ByteArray): Properties {
    val c = ByteCursor()
    c.reset(bytes)
    return c.readProperties(PropertyContext.Publish)
}
