package mqqt.session

import go.sync.Mutex
import go.time.now
import gokotlin.concurrent.AtomicLong
import gokotlin.concurrent.withLock
import mqqt.codec.Packet
import mqqt.codec.PacketId
import mqqt.codec.Properties
import mqqt.codec.ProtocolVersion
import mqqt.codec.PubRel
import mqqt.codec.Publish
import mqqt.codec.Qos
import mqqt.topic.Subscription

/** Where a session sends its packets: the connection it is attached to. */
interface Outlet {
    val version: ProtocolVersion

    /** Queues [p] for the writer without blocking; `false` when the outbound queue is full. */
    fun offer(p: Packet): Boolean

    /** Closes the connection because its subscriber cannot keep up (the slow-subscriber policy). */
    fun overflow()

    /** Whether [p] is within the client's Maximum Packet Size (5.0 CONNECT property; [MQTT-3.1.2-24]). */
    fun fits(p: Publish): Boolean
}

/**
 * Where a persistent session records its changes, so that it survives a restart (the store). The calls happen under the
 * session's lock, in the order of the changes; an implementation queues them and returns.
 */
interface Journal {
    fun inflightSaved(clientId: String, f: Outflight)
    fun inflightDeleted(clientId: String, id: PacketId)
    fun queued(clientId: String, p: Pending)
    fun dequeued(clientId: String, seq: Long)
    fun qos2Received(clientId: String, id: PacketId)
    fun qos2Released(clientId: String, id: PacketId)
}

/** A QoS 1/2 message sent to the client and not yet acknowledged ([MQTT-4.4.0-1]: resent with DUP on reconnect). */
class Outflight(
    val id: PacketId,
    val message: Message,
    val qos: Qos,
    val retain: Boolean,
    /** The identifier of the matching subscription (5.0), sent with the message. */
    val subscriptionId: Int?,
    /** PUBREC received and PUBREL sent: only PUBCOMP is missing (QoS 2). */
    val released: Boolean = false,
) {
    /**
     * The same message after its PUBREC. A new value, not a changed one: the store's writer goroutine reads the Outflight
     * it was given while the session goes on (a `var released` set under the session's lock was a data race with it).
     */
    fun asReleased(): Outflight = Outflight(id, message, qos, retain, subscriptionId, released = true)
}

/** A message waiting for room in the in-flight window, or for the client to come back; [seq] orders the queue in the store. */
class Pending(val seq: Long, val message: Message, val qos: Qos, val retain: Boolean, val subscriptionId: Int?)

/**
 * What [Session.deliver] did with a message. [Stored]: sent or queued, and written to the session's journal, so the
 * publisher's ack waits for the store's commit (`store { ackAfterCommit }`).
 */
enum class Delivery { Sent, Queued, Stored, Dropped }

/** How full queues are handled (the subset of the DSL's `OnFullQueue` the session needs). */
class SessionLimits(val maxInflight: Int, val offlineQueue: Int, val dropQos0: Boolean, val disconnectOnOverflow: Boolean)

/**
 * The state of one client id that outlives a connection: subscriptions, the QoS 1/2 messages in flight in both directions,
 * and the messages queued while the client is offline or the window is full. Every method takes the session's lock: the
 * client's own connection and the goroutines of other publishers (delivering into it) run concurrently.
 */
class Session(val clientId: String, private val limits: SessionLimits) {
    @PublishedApi internal val lock = Mutex()
    private var outlet: Outlet? = null
    private var window = limits.maxInflight
    private var lastId = 0
    private var lastSeq = 0L

    // the store of a session that outlives its connection; read and written under the session's lock
    private var journal: Journal? = null
    private val inflight = mutableListOf<Outflight>()
    private val pending = mutableListOf<Pending>()
    private val receivedQos2 = mutableSetOf<Int>()

    /** The subscriptions by the filter the client wrote (`$share/g/a/+` included); read and change them in [withSubscriptions]. */
    @PublishedApi internal val subscriptions: MutableMap<String, Subscription<Session>> = mutableMapOf()

    /** Whether the session ends with its connection (3.1.1 clean session, 5.0 session expiry 0). Owned by the broker's lock. */
    var endsWithConnection: Boolean = true

    /** Seconds the session lives on after its connection ended (5.0 Session Expiry Interval, the store's limit for 3.1.1). Owned by the broker's lock. */
    var expirySeconds: Long = 0L

    // unix milliseconds when the session's connection ended, for session expiry; 0 while connected (the session's lock)
    private var disconnectedAt: Long = 0L

    /** Whether the session expired at [nowMillis]: offline, persistent, and its expiry has passed. Call under the broker's lock. */
    fun isExpired(nowMillis: Long): Boolean {
        if (endsWithConnection) return false
        val since = lock.withLock { disconnectedAt }
        return since > 0L && since + expirySeconds * 1000 <= nowMillis
    }

    /** Records the session's changes in [j] from now on (`null`: no more). */
    fun persistTo(j: Journal?) {
        lock.withLock { journal = j }
    }

    val isPersisted: Boolean get() = lock.withLock { journal != null }

    /** Marks a restored session offline since [at] (startup). */
    fun offlineSince(at: Long) {
        lock.withLock { disconnectedAt = at }
    }

    /** The number of overlapping subscriptions of this client (a match must merge them only when it is above 1). */
    val subscriptionCount: Long get() = subscriptionTotal.load()

    @PublishedApi internal val subscriptionTotal = AtomicLong()

    val inflightCount: Int get() = lock.withLock { inflight.size }
    val qos2Count: Int get() = lock.withLock { receivedQos2.size }
    val pendingCount: Int get() = lock.withLock { pending.size }
    val isOnline: Boolean get() = lock.withLock { outlet != null }

    /**
     * Attaches the session to a new connection and resends what is in flight ([MQTT-4.4.0-1]: PUBLISH with DUP,
     * PUBREL for released QoS 2 messages), then fills the window from the queue. Call after the CONNACK was queued.
     * [receiveMaximum] is the client's (5.0 CONNECT property, [MQTT-3.3.4-9]): the window is the smaller of it and `maxInflight`.
     */
    fun attach(o: Outlet, receiveMaximum: Int = 65535) {
        lock.withLock {
            outlet = o
            window = minOf(limits.maxInflight, receiveMaximum)
            disconnectedAt = 0L
            val at = now().unixMilli()
            for (f in inflight) {
                o.offer(if (f.released) PubRel(f.id) else outgoing(o, f.message, f.qos, f.retain, true, f.id, f.subscriptionId, at))
            }
            pump(o, at)
        }
    }

    /** Puts back what the store kept of this session (at startup, before any connection). */
    fun restore(outflights: List<Outflight>, queue: List<Pending>, qos2: List<Int>) {
        lock.withLock {
            inflight.addAll(outflights)
            pending.addAll(queue)
            receivedQos2.addAll(qos2)
            lastId = outflights.maxOfOrNull { it.id.value } ?: 0
            lastSeq = queue.maxOfOrNull { it.seq } ?: 0L
        }
    }

    /** Detaches [o] if it is still the session's connection (a takeover may have attached another one already). */
    fun detach(o: Outlet, nowMillis: Long) {
        lock.withLock {
            if (outlet === o) {
                outlet = null
                disconnectedAt = nowMillis
            }
        }
    }

    /**
     * Delivers [message] at [qos] (already the minimum of the message's and the subscription's QoS). QoS 0 goes out at once
     * or is dropped (offline or queue full); QoS 1/2 takes a packet id and an in-flight slot, or waits in the queue.
     */
    fun deliver(message: Message, qos: Qos, retain: Boolean, subscriptionId: Int? = null): Delivery = lock.withLock {
        val o = outlet
        val at = now().unixMilli()
        when {
            message.isExpired(at) -> Delivery.Dropped // [MQTT-3.3.2-5]
            qos == Qos.AtMostOnce -> if (o == null) Delivery.Dropped else sendAtMostOnce(o, message, retain, subscriptionId, at)
            o == null || inflight.size >= window -> enqueue(message, qos, retain, subscriptionId)
            !send(o, message, qos, retain, subscriptionId, at) -> Delivery.Dropped
            journal != null -> Delivery.Stored
            else -> Delivery.Sent
        }
    }

    /** QoS 0 goes out at once, or is dropped: above the client's maximum packet size, or a full queue (the slow-subscriber policy). */
    private fun sendAtMostOnce(o: Outlet, message: Message, retain: Boolean, subscriptionId: Int?, at: Long): Delivery {
        val p = outgoing(o, message, Qos.AtMostOnce, retain, false, null, subscriptionId, at)
        if (!o.fits(p)) return Delivery.Dropped // [MQTT-3.1.2-25]
        if (o.offer(p)) return Delivery.Sent
        if (limits.disconnectOnOverflow && !limits.dropQos0) o.overflow()
        return Delivery.Dropped
    }

    /** A QoS 1/2 message waits for the client to come back or for room in the window, up to `offlineQueue` messages. */
    private fun enqueue(message: Message, qos: Qos, retain: Boolean, subscriptionId: Int?): Delivery {
        if (pending.size >= limits.offlineQueue) return Delivery.Dropped
        val p = Pending(++lastSeq, message, qos, retain, subscriptionId)
        pending.add(p)
        val j = journal ?: return Delivery.Queued
        j.queued(clientId, p)
        return Delivery.Stored
    }

    /** Sends a QoS 1/2 message with a new packet id; `false` when it is above the client's maximum packet size (discarded). */
    private fun send(o: Outlet, message: Message, qos: Qos, retain: Boolean, subscriptionId: Int?, at: Long): Boolean {
        val id = nextId()
        val p = outgoing(o, message, qos, retain, false, id, subscriptionId, at)
        // [MQTT-3.1.2-25]: a packet above the client's maximum is discarded as if its delivery had completed
        if (!o.fits(p)) return false
        val f = Outflight(id, message, qos, retain, subscriptionId)
        inflight.add(f)
        journal?.inflightSaved(clientId, f)
        // a QoS 1/2 message that does not fit the queue stays in flight: it is resent when the client reconnects
        if (!o.offer(p) && limits.disconnectOnOverflow) o.overflow()
        return true
    }

    /** Moves queued messages into the window while there is room; expired ones are dropped ([MQTT-3.3.2-5]). */
    private fun pump(o: Outlet, at: Long) {
        while (inflight.size < window && pending.isNotEmpty()) {
            val p = pending.removeAt(0)
            journal?.dequeued(clientId, p.seq)
            if (!p.message.isExpired(at)) send(o, p.message, p.qos, p.retain, p.subscriptionId, at)
        }
    }

    /**
     * The PUBLISH of [m] for this client: on 5.0 with the subscription identifier and the remaining message expiry
     * ([MQTT-3.3.2-6], rounded up), on 3.1.1 without properties. The message's own properties are shared, not copied, when
     * nothing is added.
     */
    private fun outgoing(o: Outlet, m: Message, qos: Qos, retain: Boolean, dup: Boolean, id: PacketId?, subscriptionId: Int?, at: Long): Publish {
        if (!o.version.isV5) return Publish(m.topic, m.payload, qos, retain, dup, id, null)
        val expiresAt = m.expiresAt
        var props = m.properties
        if (subscriptionId != null || expiresAt != null) {
            val p = m.properties?.forwarded() ?: Properties()
            subscriptionId?.let { p.subscriptionIdentifiers.add(it) }
            expiresAt?.let { p.messageExpiry = maxOf(0L, (it - at + 999) / 1000) }
            props = p
        }
        return Publish(m.topic, m.payload, qos, retain, dup, id, props)
    }

    /** A packet id that is not in flight ([MQTT-2.3.1-2]), counting up from the last one as mochi-mqtt does. */
    private fun nextId(): PacketId {
        while (true) {
            lastId = if (lastId >= 65535) 1 else lastId + 1
            val id = lastId
            if (inflight.none { it.id.value == id }) return PacketId(id)
        }
    }

    /** PUBACK (QoS 1) or PUBCOMP (QoS 2) from the client: the message is done (3.1.1 sections 4.3.2, 4.3.3). `false` for an unknown id. */
    fun complete(id: PacketId, qos: Qos): Boolean = lock.withLock {
        val at = inflight.indexOfFirst { it.id == id && it.qos == qos && (qos == Qos.AtLeastOnce || it.released) }
        if (at >= 0) {
            inflight.removeAt(at)
            journal?.inflightDeleted(clientId, id)
            outlet?.let { pump(it, now().unixMilli()) }
        }
        at >= 0
    }

    /** PUBREC from the client: the QoS 2 message is received, the broker answers PUBREL (section 4.3.3). `false` for an unknown id. */
    fun released(id: PacketId): Boolean = lock.withLock {
        val at = inflight.indexOfFirst { it.id == id && it.qos == Qos.ExactlyOnce }
        if (at >= 0) {
            val f = inflight[at].asReleased()
            inflight[at] = f
            journal?.inflightSaved(clientId, f)
        }
        at >= 0
    }

    /** An inbound QoS 2 PUBLISH: `true` when it is new (route it), `false` for a duplicate whose PUBREL has not come yet (section 4.3.3, method B). */
    fun receiveQos2(id: PacketId): Boolean = lock.withLock {
        val fresh = receivedQos2.add(id.value)
        if (fresh) journal?.qos2Received(clientId, id)
        fresh
    }

    /** PUBREL from the client: the QoS 2 id can be used again. `false` when it was not known. */
    fun releaseQos2(id: PacketId): Boolean = lock.withLock {
        val known = receivedQos2.remove(id.value)
        if (known) journal?.qos2Released(clientId, id)
        known
    }

    /** Ends the session state (clean session, or a new clean connection of the same client id). */
    fun clear() {
        lock.withLock {
            inflight.clear()
            pending.clear()
            receivedQos2.clear()
            subscriptions.clear()
            subscriptionTotal.store(0)
        }
    }

    /** A snapshot of the in-flight messages, oldest first (stats and the store). */
    fun inflightSnapshot(): List<Outflight> = lock.withLock { inflight.toList() }

    fun pendingSnapshot(): List<Pending> = lock.withLock { pending.toList() }

    /** Runs [block] with the subscriptions under the session's lock. */
    inline fun <T> withSubscriptions(block: (MutableMap<String, Subscription<Session>>) -> T): T = lock.withLock {
        val result = block(subscriptions)
        subscriptionTotal.store(subscriptions.size.toLong())
        result
    }
}
