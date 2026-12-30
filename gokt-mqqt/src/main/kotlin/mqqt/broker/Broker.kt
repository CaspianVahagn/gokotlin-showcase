package mqqt.broker

import go.context.Context
import go.crypto.rand.read
import go.encoding.hex.encodeToString
import go.errors.`is`
import go.net.Conn
import go.net.Listener
import go.net.closeResult
import go.net.errClosed
import go.net.listen
import go.os.stderr
import go.sync.Mutex
import go.time.Timer
import go.time.afterFunc
import go.time.now
import gokotlin.concurrent.AtomicBoolean
import gokotlin.concurrent.Group
import gokotlin.concurrent.group
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.onDone
import gokotlin.concurrent.seconds
import gokotlin.concurrent.onAfter
import gokotlin.concurrent.onTick
import gokotlin.concurrent.ticker
import gokotlin.concurrent.withLock
import mqqt.codec.ConnAck
import mqqt.codec.Connect
import mqqt.codec.Properties
import mqqt.codec.ProtocolVersion
import mqqt.codec.PubAck
import mqqt.codec.PubRec
import mqqt.codec.Publish
import mqqt.codec.Qos
import mqqt.codec.ReasonCode
import mqqt.codec.RetainHandling
import mqqt.codec.SubAck
import mqqt.codec.Subscribe
import mqqt.codec.UnsubAck
import mqqt.codec.Unsubscribe
import mqqt.codec.Will
import mqqt.codec.minOf
import mqqt.codec.PacketException
import mqqt.session.ClientInfo
import mqqt.store.SessionRecord
import mqqt.store.Store
import mqqt.store.SubscriptionRecord
import mqqt.codec.forwardedOrNull
import mqqt.config.BrokerOptions
import mqqt.config.OnFullQueue
import mqqt.session.Delivery
import mqqt.session.Message
import mqqt.session.Session
import mqqt.session.SessionLimits
import mqqt.topic.RetainedTree
import mqqt.topic.Subscription
import mqqt.topic.SubscriptionTrie
import mqqt.topic.TopicFilter
import mqqt.topic.TopicName

/**
 * The broker: the client and session tables, the subscription trie and the retained messages. [serve] runs it until its
 * context ends; everything else is called by the connections' goroutines.
 */
class Broker(val options: BrokerOptions, val store: Store = openStore(options.store.kind)) {
    private val lock = Mutex()
    private val delayedWills = mutableMapOf<String, Timer>()
    private val online = mutableMapOf<String, Connection>()

    /** Every connection from the start of [Connection.serve] to its end, with or without CONNECT; under the lock. */
    private val connections = mutableSetOf<Connection>()

    /** Where [report] writes its lines; `internal` for the tests. */
    internal var log: (String) -> Unit = { stderr.writeString(it + "\n") }
    private val sessions = mutableMapOf<String, Session>()
    val subscriptions = SubscriptionTrie<Session>()
    val retained = RetainedTree<Message>()
    val stats = Stats()
    private val bound = mutableListOf<Listener>()
    private var httpListener: Listener? = null
    private val stopping = AtomicBoolean()

    /** Closed by [shutdown]: ends the pause of an accept loop. */
    private val stopped = Chan<Unit>()

    private val sessionLimits = options.limits.let {
        SessionLimits(
            maxInflight = it.maxInflight,
            offlineQueue = it.offlineQueue,
            dropQos0 = it.onFullQueue != OnFullQueue.Disconnect,
            disconnectOnOverflow = it.onFullQueue != OnFullQueue.Drop,
        )
    }

    /**
     * Whether the PUBACK / PUBREC of a message that the store keeps waits for the store's commit (`store { ackAfterCommit }`,
     * default on; only a store that commits later, SQLite, has to wait).
     */
    private val ackAfterCommit = options.store.ackAfterCommit && store.commitsLater

    /** The longest session expiry the broker grants, in seconds (`store { sessionExpiry }`). */
    private val maxSessionExpiry: Long = options.store.sessionExpiry.seconds().toLong()

    init {
        recover()
    }

    /** Loads what the store kept: retained messages and persistent sessions with their subscriptions and messages. */
    private fun recover() {
        val state = store.load()
        val at = now().unixMilli()
        for (m in state.retained) {
            if (m.isExpired(at)) store.retainedDeleted(m.topic) else retained.set(m.topic, m)
        }
        for (stored in state.sessions) {
            val r = stored.record
            val session = Session(r.clientId, sessionLimits)
            session.endsWithConnection = false
            session.expirySeconds = r.expiry
            session.offlineSince(if (r.disconnectedAt > 0L) r.disconnectedAt else at) // 0: online when the broker stopped
            if (session.isExpired(at)) {
                store.sessionDeleted(r.clientId)
                continue
            }
            session.restore(stored.inflight, stored.queued, stored.qos2)
            for (sr in stored.subscriptions) {
                val filter = TopicFilter.parse(sr.request.filter) ?: continue
                val sub = Subscription(session, r.clientId, filter, sr.request, sr.identifier)
                subscriptions.subscribe(sub)
                session.withSubscriptions { it[filter.raw] = sub }
            }
            session.persistTo(store)
            sessions[r.clientId] = session
        }
    }

    /** Removes the persistent sessions whose expiry passed ([MQTT-3.1.2-23]); runs on an interval, tests call it with a clock. */
    fun expireSessions(nowMillis: Long): Int {
        val expired = lock.withLock {
            val gone = sessions.values.filter { online[it.clientId] == null && it.isExpired(nowMillis) }
            for (s in gone) sessions.remove(s.clientId)
            gone
        }
        for (s in expired) {
            dropSubscriptions(s)
            s.clear()
            store.sessionDeleted(s.clientId)
        }
        return expired.size
    }

    private fun runExpiry(ctx: Context) {
        val t = ticker(5.seconds)
        try {
            while (true) {
                select {
                    onTick(t) { expireSessions(now().unixMilli()) }
                    onDone(ctx) { return }
                }
            }
        } finally {
            t.stop()
        }
    }

    /** Opens the listeners (so that `:0` gets a port before [serve]); the bound addresses, in the order of the options. */
    fun bind(): List<String> {
        if (bound.isEmpty()) for (l in options.listeners) bound.add(listen("tcp", l.address))
        if (httpListener == null) options.httpAddress?.let { httpListener = listen("tcp", it) }
        return bound.map { it.addr().string() }
    }

    /** The bound address of the HTTP server (after [bind]), `null` without `http(..)`. */
    val httpAddress: String? get() = httpListener?.addr()?.string()

    /** Accepts clients until [ctx] ends, then closes the listeners and every connection and waits for them. */
    fun serve(ctx: Context) {
        bind()
        group(ctx) { gctx ->
            val g = this
            for (ln in bound) go { acceptLoop(ln, g) }
            if (options.sysInterval > 0.seconds) go { runSys(gctx, options.sysInterval) }
            httpListener?.let { ln -> go { runHttp(gctx, ln) } }
            go { runExpiry(gctx) }
            go {
                select { onDone(gctx) { } }
                shutdown()
            }
        }
        store.close() // every connection has ended: the last writes are flushed
    }

    /** Serves one connection that the embedding program accepted itself (any `net.Conn`: a pipe, a TLS or WebSocket stream). Blocks. */
    fun accept(conn: Conn) {
        Connection(this, conn).serve()
    }

    /** Serves what [ln] accepts in [g] until the broker stops or the listener is closed; `internal` for its test. */
    internal fun acceptLoop(ln: Listener, g: Group) {
        val pause = AcceptPause(stopped)
        while (!stopping.load()) {
            val c = try {
                ln.accept()
            } catch (e: Exception) {
                if (stopping.load() || (e is GoError && `is`(e, errClosed))) return
                pause.after(e)
                continue
            }
            pause.reset()
            g.go { Connection(this, c).serve() }
        }
    }

    /**
     * Stops accepting and closes every connection. Their wills are published (the server closed the network connection,
     * 5.0 3.1.2.5), delayed wills at once: after the shutdown nothing would send them.
     */
    fun shutdown() {
        if (!stopping.compareAndSwap(false, true)) return
        stopped.close()
        for (ln in bound) ln.closeResult() // a second close is an error that nobody needs
        // [stopping] is set before this lock is taken: a connection is either in the snapshot or [register] refuses it
        val all = lock.withLock { connections.toList() }
        for (c in all) c.stop()
        val delayed = lock.withLock {
            val ids = delayedWills.keys.sorted()
            for (id in ids) delayedWills[id]?.stop()
            ids
        }
        for (id in delayed) firePendingWill(id)
    }

    val isStopping: Boolean get() = stopping.load()

    /** Tracks [conn] so that [shutdown] can close it; `false` when the broker stops already. */
    internal fun register(conn: Connection): Boolean = lock.withLock { !stopping.load() && connections.add(conn) }

    internal fun unregister(conn: Connection) {
        lock.withLock { connections.remove(conn) }
    }

    internal val connectionCount: Int get() = lock.withLock { connections.size }

    // ---- CONNECT

    /**
     * Checks a CONNECT and hands the session over: `null` when it is refused (the CONNACK went out already). A client id
     * that is online is taken over ([MQTT-3.1.4-3]): the old connection is closed and its end awaited before the session moves.
     */
    fun connect(conn: Connection, c: Connect): Session? {
        val v5 = c.version.isV5
        fun refuse(reason: ReasonCode): Session? {
            // 5.0: mochi-mqtt's refusal carries the reason string and its Receive Maximum
            val props = if (!v5) null else Properties().apply {
                reasonString = reason.text
                receiveMaximum = options.mqtt5.receiveMaximum
            }
            conn.writeNow(ConnAck(false, reason, props))
            return null
        }
        if (c.version !in options.protocols) return refuse(ReasonCode.UnsupportedProtocolVersion)
        if (c.clientId.isEmpty() && !c.clean && !v5) return refuse(ReasonCode.ClientIdentifierNotValid) // [MQTT-3.1.3-8]
        if (!options.authenticator.check(c.username, c.password)) {
            // 3.1.1 return code 5 "not authorized", as mochi-mqtt answers a wrong password; 5.0 0x86
            return refuse(if (v5) ReasonCode.BadUserNameOrPassword else ReasonCode.NotAuthorized)
        }
        if (v5 && c.properties?.authenticationMethod != null) return refuse(ReasonCode.BadAuthenticationMethod) // no enhanced auth (4.12)
        if (isStopping) return refuse(if (v5) ReasonCode.ServerShuttingDown else ReasonCode.ServerUnavailable)
        // 5.0 Session Expiry Interval ([MQTT-3.1.2-23]), at most the store's limit; 3.1.1: clean session 0 keeps the session that long
        val requested = if (v5) c.properties?.sessionExpiry ?: 0L else if (c.clean) 0L else maxSessionExpiry
        val expiry = minOf(requested, maxSessionExpiry)
        val assigned = c.clientId.isEmpty()
        val id = if (assigned) newClientId() else c.clientId // [MQTT-3.1.3-6]

        val claim = lock.withLock {
            if (online.size >= options.limits.maxClients && online[id] == null) null else claimLocked(conn, c, id, expiry)
        }
        conn.sessionExpiry = expiry
        if (claim == null) return refuse(if (v5) ReasonCode.ServerBusy else ReasonCode.ServerUnavailable)
        claim.previous?.let { old ->
            old.close(ReasonCode.SessionTakenOver)
            select {
                onReceive(old.finished) { }
                onAfter(5.seconds) { }
            }
        }
        stats.connected()
        val props = if (!v5) null else Properties().apply {
            receiveMaximum = options.mqtt5.receiveMaximum // 3.2.2.3.3, always sent as mochi-mqtt does
            if (options.mqtt5.topicAliasMaximum > 0) topicAliasMaximum = options.mqtt5.topicAliasMaximum
            if (!options.retained.enabled) retainAvailable = 0 // [MQTT-3.2.2-13]
            if (assigned) assignedClientId = id // [MQTT-3.2.2-16]
            options.limits.serverKeepAlive?.let { serverKeepAlive = it } // [MQTT-3.2.2-21]
            if (requested > expiry) sessionExpiry = expiry // the broker's limit is lower than the request
        }
        // the writer does not run yet and the queue is empty: offer, not reply (a takeover's close may take the free slot)
        conn.offer(ConnAck(claim.present, ReasonCode.Success, props)) // [MQTT-3.2.2-1..3]
        return claim.session
    }

    /** What a CONNECT claimed under the broker's lock: its session, whether that existed, and the connection it takes over. */
    private class Claim(val session: Session, val present: Boolean, val previous: Connection?)

    /** Under the broker's lock: [conn] takes the client id [id], with the session it continues or a new one. */
    private fun claimLocked(conn: Connection, c: Connect, id: String, expiry: Long): Claim {
        val previous = online[id]
        online[id] = conn
        delayedWills.remove(id)?.stop() // [MQTT-3.1.3-9]: the client is back before its will delay passed
        pendingWills.remove(id) // also when the timer has fired and waits for the lock
        var s = sessions[id]
        // [MQTT-3.1.2-6] / [MQTT-3.1.2-4]: a clean session / clean start starts over, so does an expired session
        if (s != null && (c.clean || s.endsWithConnection || s.isExpired(now().unixMilli()))) {
            dropSubscriptions(s)
            s.clear()
            if (s.isPersisted) store.sessionDeleted(id)
            s.persistTo(null)
            s = null
        }
        val session = s ?: Session(id, sessionLimits).also { sessions[id] = it }
        session.endsWithConnection = expiry == 0L
        session.expirySeconds = expiry
        if (expiry > 0L) {
            store.sessionSaved(SessionRecord(id, expiry, 0L))
            session.persistTo(store)
        }
        return Claim(session, present = s != null, previous)
    }

    /** The CONNACK is queued: resend what is in flight and start delivering. */
    fun attached(conn: Connection, session: Session) {
        session.attach(conn, conn.receiveMaximum)
        hook { for (h in options.hooks.onConnect) h(conn.info) }
    }

    /** Runs hook code; an exception of a hook is counted and does not end the client's connection. */
    private inline fun hook(block: () -> Unit) {
        if (options.hooks.isEmpty) return
        try {
            block()
        } catch (e: Exception) {
            stats.hookFailures.add(1)
        }
    }

    /**
     * The connection ended. [will] is the will to publish (an abrupt close, [MQTT-3.1.2-8]), `null` after DISCONNECT
     * ([MQTT-3.14.4-3]) or at shutdown. A connection that was taken over leaves the session alone.
     */
    fun disconnected(conn: Connection, will: Will?) {
        stats.clientsConnected.add(-1)
        val session = conn.session ?: return
        var expiry = 0L
        val persistent = lock.withLock {
            expiry = if (session.endsWithConnection) 0L else session.expirySeconds
            if (online[session.clientId] === conn) {
                online.remove(session.clientId)
                if (session.endsWithConnection) { // [MQTT-3.1.2-6]: a clean session ends with its connection
                    sessions.remove(session.clientId)
                    dropSubscriptions(session)
                    session.clear()
                    if (session.isPersisted) store.sessionDeleted(session.clientId) // its expiry became 0 at DISCONNECT
                    session.persistTo(null)
                }
            }
            session.isPersisted
        }
        val at = now().unixMilli()
        session.detach(conn, at)
        if (persistent) store.sessionSaved(SessionRecord(session.clientId, expiry, at))
        // the will goes out whenever the network connection closed without DISCONNECT: also on a takeover and on shutdown
        // (5.0 3.1.2.5 "the Server closes the Network Connection"; mochi-mqtt does the same), so a retained will survives a restart
        if (will != null) {
            // 5.0 Will Delay Interval (3.1.3.2.2): later, unless the client comes back; at the latest when the session ends
            val delay = minOf(will.properties?.willDelay ?: 0L, expiry)
            if (delay > 0L && !isStopping) delayWill(conn.info, session.clientId, will, delay)
            else publishWill(conn.info, session.clientId, will)
        }
        hook { for (h in options.hooks.onDisconnect) h(conn.info) }
    }

    private val pendingWills = mutableMapOf<String, () -> Unit>() // under the lock, with delayedWills

    private fun delayWill(info: ClientInfo, clientId: String, will: Will, delay: Long) {
        lock.withLock {
            if (online[clientId] != null) return // the client was back before the end of its old connection was noticed
            pendingWills[clientId] = { publishWill(info, clientId, will) }
            delayedWills[clientId] = afterFunc(delay.seconds) { firePendingWill(clientId) }!!
        }
    }

    /** Publishes the delayed will of [clientId] unless the client came back in the meantime. */
    private fun firePendingWill(clientId: String) {
        val publish = lock.withLock {
            delayedWills.remove(clientId)
            pendingWills.remove(clientId)
        }
        publish?.invoke()
    }

    private fun publishWill(info: ClientInfo, clientId: String, will: Will) {
        if (!options.acl.canPublish(info, will.topic)) return // the will is a publish of its client: the same ACL
        val at = now().unixMilli()
        val props = will.properties
        val m = Message(will.topic, will.payload, will.qos, will.retain, clientId, at, props?.messageExpiry?.let { at + it * 1000 }, props?.forwardedOrNull())
        if (will.retain) retain(m)
        route(m, mutableListOf())
    }

    /** A DISCONNECT changed the session expiry ([MQTT-3.14.2-2]: not from 0 to more). */
    fun expiryChanged(conn: Connection, session: Session, requested: Long) {
        if (conn.sessionExpiry == 0L && requested != 0L) throw PacketException(ReasonCode.ProtocolError, "session expiry set at DISCONNECT")
        val expiry = minOf(requested, maxSessionExpiry)
        lock.withLock {
            session.expirySeconds = expiry
            session.endsWithConnection = expiry == 0L
        }
    }

    private fun newClientId(): String {
        val b = ByteArray(9)
        read(b)
        return "gk" + encodeToString(b)
    }

    // ---- PUBLISH

    /**
     * An inbound PUBLISH: acknowledge and route it. Without a store that commits later the ack goes out first (the order of
     * mochi-mqtt: the publisher sees its ack first). With one, a message that the store keeps (retained, queued for an offline
     * persistent session, in flight to a persistent one) is acknowledged after the commit that holds it, so that an
     * acknowledged message survives a crash; the reader of this connection waits for it, other connections go on.
     */
    fun publish(conn: Connection, session: Session, p: Publish) {
        stats.messagesReceived.add(1)
        val topic = TopicName.of(p.topic) ?: throw PacketException(ReasonCode.TopicNameInvalid, "topic name '${p.topic}'") // [MQTT-3.3.2-2]
        val id = p.packetId
        // [MQTT-3.3.5-2]: an unauthorized PUBLISH is acknowledged as usual (3.1.1) and dropped; 5.0 says why in the ack
        val allowed = options.acl.canPublish(conn.info, p.topic)
        val reason = if (allowed || !conn.version.isV5) ReasonCode.Success else ReasonCode.NotAuthorized
        val v5 = conn.version.isV5
        if (p.retain && v5 && !options.retained.enabled) throw PacketException(ReasonCode.RetainNotSupported, "retain") // [MQTT-3.3.1-13]
        var fresh = true
        // before the first write of this PUBLISH: a commit that fails from here on may have held one of them
        val failedBefore = if (ackAfterCommit) store.failedCommits else 0L
        val ack = when (p.qos) {
            Qos.AtMostOnce -> null
            Qos.AtLeastOnce -> PubAck(id!!, reason)
            Qos.ExactlyOnce -> {
                fresh = session.receiveQos2(id!!) // a resent QoS 2 PUBLISH before PUBREL is not routed again
                // [MQTT-3.3.4-8]: more unreleased QoS 2 PUBLISH than the Receive Maximum the broker announced
                if (v5 && fresh && session.qos2Count > options.mqtt5.receiveMaximum) throw PacketException(ReasonCode.ReceiveMaximumExceeded, "receive maximum")
                PubRec(id, reason)
            }
        }
        if (ack != null && !ackAfterCommit) conn.reply(ack)
        // 4.7.2: clients do not publish into $SYS (mochi-mqtt drops them too)
        val stored = allowed && fresh && !topic.isSystem && forward(conn, session, p, v5)
        if (ack != null && ackAfterCommit) {
            // a failed commit is no ack: the client sends the message again after it reconnects
            if (stored && !store.awaitCommit(conn.commits, failedBefore)) throw PacketException(ReasonCode.UnspecifiedError, "store commit failed")
            conn.reply(ack)
        }
    }

    /** Retains and routes an accepted PUBLISH and runs the publish hooks; `true` when the store got a write for it. */
    private fun forward(conn: Connection, session: Session, p: Publish, v5: Boolean): Boolean {
        val at = now().unixMilli()
        val props = if (v5) p.properties else null
        // 5.0: the properties for the subscribers ([MQTT-3.3.2-17], [MQTT-3.3.2-20], user properties [MQTT-3.3.2-18]) and the expiry
        val m = Message(p.topic, p.payload, p.qos, p.retain, session.clientId, at, props?.messageExpiry?.let { at + it * 1000 }, props?.forwardedOrNull())
        val retainStored = p.retain && retain(m) // [MQTT-3.3.1-5]
        val routeStored = route(m, conn.matches)
        hook { for (h in options.hooks.onPublish) if (h.wants(m.topic)) h.block(m) }
        return retainStored || routeStored
    }

    /** Stores or clears ([MQTT-3.3.1-10]: an empty payload) the retained message of a topic; `true` when the store got a write. */
    private fun retain(m: Message): Boolean {
        if (!options.retained.enabled) return false
        if (m.payload.isEmpty()) {
            val known = retained.get(m.topic) != null
            if (known) store.retainedDeleted(m.topic)
            retained.set(m.topic, null)
            return known
        }
        if (retained.size >= options.retained.maxMessages && retained.get(m.topic) == null) return false
        retained.set(m.topic, m)
        store.retainedSaved(m)
        return true
    }

    /**
     * Delivers [m] to every matching subscription ([matches] is the caller's scratch list). A client whose subscriptions
     * overlap gets the message once, at the highest QoS of its matching subscriptions. `true` when a delivery was written
     * to the journal of a persistent session.
     */
    fun route(m: Message, matches: MutableList<Subscription<Session>>): Boolean {
        subscriptions.match(m.topic, matches)
        if (matches.size > 1 && matches.any { it.subscriber.subscriptionCount > 1 }) mergeOverlapping(matches)
        var stored = false
        for (sub in matches) if (deliver(sub, m, minOf(m.qos, sub.qos), false)) stored = true
        matches.clear()
        return stored
    }

    /** Delivers [m] to one subscription; `true` when the session wrote it to its journal ([Delivery.Stored]). */
    private fun deliver(sub: Subscription<Session>, m: Message, qos: Qos, retainedCopy: Boolean): Boolean {
        if (sub.options.noLocal && m.origin == sub.clientId) return false // [MQTT-3.8.3-3]
        // [MQTT-3.3.1-9]: a live message goes out with retain 0, unless 5.0 "retain as published"; a retained copy keeps it
        val retain = retainedCopy || (sub.options.retainAsPublished && m.retain)
        return when (sub.subscriber.deliver(m, qos, retain, sub.identifier)) {
            Delivery.Dropped -> {
                stats.messagesDropped.add(1)
                false
            }
            Delivery.Stored -> true
            Delivery.Sent, Delivery.Queued -> false
        }
    }

    /** Keeps one entry per client: the subscription with the highest QoS. */
    private fun mergeOverlapping(matches: MutableList<Subscription<Session>>) {
        var i = 0
        while (i < matches.size) {
            val s = matches[i]
            val first = matches.indexOfFirst { it.subscriber === s.subscriber }
            if (first < i) {
                if (s.qos.code > matches[first].qos.code) matches[first] = s
                matches.removeAt(i)
            } else {
                i++
            }
        }
    }

    // ---- SUBSCRIBE / UNSUBSCRIBE

    fun subscribe(conn: Connection, session: Session, p: Subscribe) {
        val granted = mutableListOf<ReasonCode>()
        val withRetained = mutableListOf<Subscription<Session>>() // the accepted ones that get the retained messages
        for (req in p.subscriptions) {
            val filter = TopicFilter.parse(req.filter)
            val reason = when {
                filter == null -> ReasonCode.TopicFilterInvalid
                filter.isShared && req.noLocal -> ReasonCode.ProtocolError // [MQTT-3.8.3-4]
                !options.acl.canSubscribe(conn.info, filter.filter) -> ReasonCode.NotAuthorized
                else -> ReasonCode.granted(req.qos) // [MQTT-3.9.3-1] the requested QoS (the broker supports QoS 2)
            }
            granted.add(reason)
            if (filter == null || reason.isError) continue
            val sub = Subscription(session, session.clientId, filter, req, p.properties?.subscriptionIdentifiers?.firstOrNull())
            val isNew = subscriptions.subscribe(sub) // [MQTT-3.8.4-3] replaces an existing one
            session.withSubscriptions { it[filter.raw] = sub }
            if (session.isPersisted) store.subscriptionSaved(session.clientId, SubscriptionRecord(req, sub.identifier))
            // [MQTT-3.8.4-4]; 4.8.2: none for a shared subscription; 5.0 retain handling (3.8.3.1)
            val sendRetained = !filter.isShared && when (req.retainHandling) {
                RetainHandling.SendOnSubscribe -> true
                RetainHandling.SendOnNewSubscribe -> isNew
                RetainHandling.DoNotSend -> false
            }
            if (sendRetained) withRetained.add(sub)
            hook { for (h in options.hooks.onSubscribe) h(conn.info, filter.raw) }
        }
        // 5.0: the user properties of the SUBSCRIBE come back in the SUBACK, as mochi-mqtt does (allowed unless [MQTT-3.1.2-29])
        val echo = p.properties?.user?.takeIf { it.isNotEmpty() && conn.problemInformation }
        conn.reply(SubAck(p.packetId, granted, echo?.let { u -> Properties().apply { user.addAll(u) } })) // [MQTT-3.8.4-1]
        val found = mutableListOf<Message>()
        for (sub in withRetained) {
            retained.matching(sub.filter.filter, found)
            for (m in found) deliver(sub, m, minOf(m.qos, sub.qos), true)
            found.clear()
        }
    }

    fun unsubscribe(conn: Connection, session: Session, p: Unsubscribe) {
        val reasons = p.filters.map { raw ->
            val filter = TopicFilter.parse(raw)
            val removed = filter != null && subscriptions.unsubscribe(session.clientId, filter)
            session.withSubscriptions { it.remove(raw) }
            if (removed && session.isPersisted) store.subscriptionDeleted(session.clientId, raw)
            if (removed) ReasonCode.Success else ReasonCode.NoSubscriptionExisted
        }
        conn.reply(UnsubAck(p.packetId, if (conn.version.isV5) reasons else emptyList())) // [MQTT-3.10.4-4]
    }

    /** Removes every subscription of [session] from the trie (clean session, takeover by a clean connection). */
    private fun dropSubscriptions(session: Session) {
        val subs = session.withSubscriptions { it.values.toList() }
        for (s in subs) subscriptions.unsubscribe(session.clientId, s.filter)
    }

    // ---- inspection (stats, tests)

    val onlineCount: Int get() = lock.withLock { online.size }
    val sessionCount: Int get() = lock.withLock { sessions.size }

    fun sessionOf(clientId: String): Session? = lock.withLock { sessions[clientId] }
}

/**
 * The wait after a failed `accept` (no file descriptor is free, say), as nats-server's: 10 ms, doubling up to 1 s, so that
 * a lasting failure does not occupy a core. A successful `accept` starts it over; closing [stop] ends the wait at once.
 */
private class AcceptPause(private val stop: RecvChan<Unit>) {
    private var millis = 10L

    fun reset() {
        millis = 10L
    }

    /** Logs [error] and waits. */
    fun after(error: Exception) {
        stderr.writeString("gokt-mqqt: accept failed, next try in ${millis}ms: ${error.message}\n")
        select {
            onReceive(stop) {}
            onAfter(millis.milliseconds) {}
        }
        millis = minOf(millis * 2, 1000L)
    }
}
