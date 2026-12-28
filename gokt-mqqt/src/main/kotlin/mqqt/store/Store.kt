package mqqt.store

import go.sync.Mutex
import gokotlin.concurrent.withLock
import mqqt.codec.PacketId
import mqqt.codec.SubscriptionRequest
import mqqt.session.Journal
import mqqt.session.Message
import mqqt.session.Outflight
import mqqt.session.Pending

/** A session that outlives its connection: [expiry] in seconds after [disconnectedAt] (unix ms, 0 while connected). */
class SessionRecord(val clientId: String, val expiry: Long, val disconnectedAt: Long)

/** A subscription of a stored session; [identifier] is the 5.0 subscription identifier. */
class SubscriptionRecord(val request: SubscriptionRequest, val identifier: Int?)

/** Everything a store kept of one session, in the order the broker needs it (in flight and queue oldest first). */
class StoredSession(
    val record: SessionRecord,
    val subscriptions: List<SubscriptionRecord>,
    val inflight: List<Outflight>,
    val queued: List<Pending>,
    val qos2: List<Int>,
)

class StoredState(val sessions: List<StoredSession>, val retained: List<Message>)

/**
 * What survives a restart: persistent sessions (their subscriptions, the QoS 1/2 messages in flight in both directions, the
 * queue) and the retained messages. The writes return at once and are applied in order; [flush] waits until they are
 * durable, [close] flushes and releases the store. [MemoryStore] and [SqliteStore] pass the same tests.
 */
interface Store : Journal {
    /**
     * Whether a write is durable only after a later commit (the batched SQLite writer). The broker then holds the PUBACK /
     * PUBREC of a message it wrote to the store until [awaitCommit] returns (`store { ackAfterCommit }`).
     */
    val commitsLater: Boolean

    /** How many commits have failed so far; read it before the writes that [awaitCommit] is to vouch for. */
    val failedCommits: Long

    /**
     * Waits until every write the calling goroutine queued before is committed; `false` when a commit failed since
     * [failedBefore] ([failedCommits] before those writes). The writes may be in an earlier transaction than this wait, so
     * the answer of one commit is not enough; a failure of another caller's writes in that time counts too. [signal]
     * is the caller's channel (capacity 1), reused for every wait of the caller, so that waiting allocates no channel.
     */
    fun awaitCommit(signal: Chan<Boolean>, failedBefore: Long): Boolean

    fun sessionSaved(r: SessionRecord)

    /** Deletes the session with its subscriptions, in-flight messages, queue and QoS 2 ids. */
    fun sessionDeleted(clientId: String)
    fun subscriptionSaved(clientId: String, s: SubscriptionRecord)
    fun subscriptionDeleted(clientId: String, filter: String)
    fun retainedSaved(m: Message)
    fun retainedDeleted(topic: String)
    fun load(): StoredState
    fun flush()
    fun close()
}

private class MemorySession(var record: SessionRecord) {
    val subscriptions = mutableMapOf<String, SubscriptionRecord>()
    val inflight = mutableListOf<Outflight>()
    val queued = mutableListOf<Pending>()
    val qos2 = mutableSetOf<Int>()
}

/**
 * The store without `--store`: the same state in maps. A broker that is given the same instance again (a restart in a test,
 * an embedding program that replaces its broker) finds its sessions and retained messages back.
 */
class MemoryStore : Store {
    private val lock = Mutex()
    private val sessions = mutableMapOf<String, MemorySession>()
    private val retained = mutableMapOf<String, Message>()

    // a write for a session that is not saved (yet) is dropped: the broker saves a session before anything else of it
    private inline fun session(clientId: String, block: (MemorySession) -> Unit) {
        lock.withLock { sessions[clientId]?.let(block) }
    }

    override fun sessionSaved(r: SessionRecord) {
        lock.withLock {
            val s = sessions[r.clientId]
            if (s == null) sessions[r.clientId] = MemorySession(r) else s.record = r
        }
    }

    override fun sessionDeleted(clientId: String) {
        lock.withLock { sessions.remove(clientId) }
    }

    override fun subscriptionSaved(clientId: String, s: SubscriptionRecord) = session(clientId) { it.subscriptions[s.request.filter] = s }

    override fun subscriptionDeleted(clientId: String, filter: String) = session(clientId) { it.subscriptions.remove(filter) }

    override fun inflightSaved(clientId: String, f: Outflight) = session(clientId) { s ->
        val at = s.inflight.indexOfFirst { it.id == f.id }
        if (at >= 0) s.inflight[at] = f else s.inflight.add(f)
    }

    override fun inflightDeleted(clientId: String, id: PacketId) = session(clientId) { s ->
        val at = s.inflight.indexOfFirst { it.id == id }
        if (at >= 0) s.inflight.removeAt(at)
    }

    override fun queued(clientId: String, p: Pending) = session(clientId) { it.queued.add(p) }

    override fun dequeued(clientId: String, seq: Long) = session(clientId) { s ->
        val at = s.queued.indexOfFirst { it.seq == seq }
        if (at >= 0) s.queued.removeAt(at)
    }

    override fun qos2Received(clientId: String, id: PacketId) = session(clientId) { it.qos2.add(id.value) }

    override fun qos2Released(clientId: String, id: PacketId) = session(clientId) { it.qos2.remove(id.value) }

    override fun retainedSaved(m: Message) {
        lock.withLock { retained[m.topic] = m }
    }

    override fun retainedDeleted(topic: String) {
        lock.withLock { retained.remove(topic) }
    }

    override fun load(): StoredState = lock.withLock {
        val stored = sessions.values.sortedBy { it.record.clientId }.map { s ->
            StoredSession(
                s.record,
                s.subscriptions.values.sortedBy { it.request.filter },
                s.inflight.toList(),
                s.queued.toList(),
                s.qos2.sorted(),
            )
        }
        StoredState(stored, retained.values.sortedBy { it.topic })
    }

    override val commitsLater: Boolean get() = false

    override val failedCommits: Long get() = 0L
    override fun awaitCommit(signal: Chan<Boolean>, failedBefore: Long): Boolean = true // every write is done when its call returns

    override fun flush() {}

    override fun close() {}
}
