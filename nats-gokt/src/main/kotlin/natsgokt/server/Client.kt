package natsgokt.server

import go.errors.`is`
import go.net.Conn
import go.net.closeResult
import go.net.splitHostPort
import go.os.errDeadlineExceeded
import go.sync.Mutex
import go.time.newTicker
import go.time.now
import gokotlin.concurrent.AtomicBoolean
import gokotlin.concurrent.AtomicLong
import gokotlin.concurrent.onAfter
import gokotlin.concurrent.withLock
import natsgokt.auth.*
import natsgokt.protocol.*
import natsgokt.subject.MatchCache
import natsgokt.subject.isValidLiteralSubject
import natsgokt.subject.isValidSubject
import natsgokt.stream.API_PREFIX

private const val MIN_READ_BUFFER = 512
private const val MAX_READ_BUFFER = 64 * 1024

private val NO_RESPONDERS_HEAD = "NATS/1.0 503\r\nNats-Subject: ".encodeToByteArray()
private val HEADER_END = "\r\n\r\n".encodeToByteArray()

/**
 * One client connection, three goroutines: the reader ([readLoop]) parses and handles ops, the writer ([writeLoop]) writes what
 * [out] collects, the keeper ([keepAliveLoop]) enforces the auth timeout and pings. Messages for this client are appended to [out]
 * by the readers of the publishers.
 */
class Client internal constructor(val server: Server, val conn: Conn, val id: Long) {
    private val limits = server.options.limits
    private val parser = Parser(limits.maxControlLine.bytes.toInt(), limits.maxPayload.bytes.toInt()).also {
        it.expectConnect = server.authenticator.required
        it.acceptsHeaders = false // until CONNECT asks for them
    }
    private val cache = MatchCache(server.sublist)
    private val captureCache = server.streams?.let { MatchCache(it.capturing) }
    val out = Outbound(
        stallAbove = if (limits.noFastProducerStall) Int.MAX_VALUE else (limits.maxPending.bytes / 4 * 3).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
    )

    /** The time this client, as a producer, may still wait for slow subscribers; only its reader uses it. */
    private val stall = StallBudget()

    private val subsLock = Mutex()
    private val subs = HashMap<String, Subscription>()

    // CONNECT state: only the reader reads and writes these, except `headers` and `permissions` (read by publishers' readers when
    // they deliver; `permissions` is set once, before the client can have a subscription)
    private var verbose = true
    private var pedantic = true
    private var echo = true
    private var noResponders = false
    private var protocol = 0
    private var firstPongSent = false
    private var connected = false
    private val headers = AtomicBoolean()
    private var permissions: ClientPermissions? = null

    /** Closed when CONNECT authenticated the client: ends the auth timeout. */
    private val authenticated = Chan<Unit>()
    var name: String = ""
        private set
    var lang: String = ""
        private set
    var clientVersion: String = ""
        private set

    val remote: String = remoteAddress(conn)
    private val remoteHost: String = runCatching { splitHostPort(remote).first }.getOrDefault("")
    val startedAt = now()

    // keepalive: the reader notes the time of every read and resets the outstanding pings on PONG
    private val lastIn = AtomicLong(now().unixNano())
    private val pingsOut = AtomicLong()

    private val inMsgs = AtomicLong()
    private val inBytes = AtomicLong()

    val subscriptionCount: Int get() = subsLock.withLock { subs.size }

    /**
     * Reads until the connection ends; then the client is closed and its subscriptions are removed. The end of the connection
     * (EOF, a reset, the server closed it or stopped the reading for a drain) is thrown as its GoError ([runReader]).
     */
    fun readLoop() {
        var buf = ByteArray(MIN_READ_BUFFER)
        var shortReads = 0
        try {
            sendInfo()
            if (!server.admit(this)) {
                out.err("maximum connections exceeded")
                return
            }
            while (true) {
                val n = conn.read(buf)
                lastIn.store(now().unixNano())
                stall.reset()
                var msgs = 0L
                var bytes = 0L
                parser.feed(buf, n)
                while (true) {
                    val op = parser.next() ?: break
                    if (op is Publish) {
                        msgs++
                        bytes += op.payload.size
                    }
                    handle(op)
                }
                if (msgs > 0) {
                    inMsgs.add(msgs)
                    inBytes.add(bytes)
                    server.stats.received(msgs, bytes)
                }
                // nats-server's read buffer policy: grow when a read fills it, shrink after a run of small reads
                if (n == buf.size && buf.size < MAX_READ_BUFFER) {
                    buf = ByteArray(buf.size * 2)
                    shortReads = 0
                } else if (n < buf.size / 2 && buf.size > MIN_READ_BUFFER && ++shortReads > 2) {
                    buf = ByteArray(buf.size / 2)
                    shortReads = 0
                }
            }
        } catch (e: ProtocolException) {
            e.reply?.let { out.err(it) }
        } finally {
            close()
            removeAllSubscriptions()
            server.removeClient(this)
        }
    }

    /** Writes what is queued until the client closes; a failed or timed out write closes it. */
    fun writeLoop() {
        try {
            var closing = false
            while (!closing) {
                select {
                    onReceive(out.wake) { }
                    onReceive(out.done) { closing = true }
                }
                val chunk = out.take()
                if (chunk.length > 0) {
                    conn.setWriteDeadline(server.writeDeadline())
                    conn.write(chunk.bytes())
                    out.written()
                    server.stats.sent(chunk.length.toLong())
                }
            }
        } catch (e: GoError) {
            // a client that does not read for writeDeadline is a slow consumer (nats-server: SlowConsumerWriteDeadline)
            if (`is`(e, errDeadlineExceeded) && out.abort()) server.stats.slowConsumers.add(1) else close()
            if (!isExpectedEnd(e)) throw e
        } finally {
            conn.closeResult() // slowConsumer may have closed it: a second close is an error, not a failure
        }
    }

    /** The auth timeout, then a `PING` every pingInterval without input; ends when the client closes. */
    fun keepAliveLoop() {
        if (server.authenticator.required) {
            var timedOut = false
            select {
                onReceive(authenticated) { }
                onReceive(out.done) { }
                onAfter(limits.authTimeout) { timedOut = true }
            }
            if (timedOut) {
                out.err(AUTHENTICATION_TIMEOUT)
                close()
                return
            }
        }
        val ticker = newTicker(limits.pingInterval)
        try {
            var closing = false
            while (!closing) {
                select {
                    onReceive(out.done) { closing = true }
                    onReceive(ticker.c) { checkAlive() }
                }
            }
        } finally {
            ticker.stop()
        }
    }

    /** nats-server's ping timer: no `PING` right after input; `-ERR 'Stale Connection'` when maxPingsOut went unanswered. */
    private fun checkAlive() {
        if (now().unixNano() - lastIn.load() < limits.pingInterval.toLong()) return
        if (pingsOut.load() + 1 > limits.maxPingsOut) {
            out.err("Stale Connection")
            close()
            return
        }
        pingsOut.add(1)
        out.frame(PING_FRAME)
    }

    /** Closes the client once: the writer flushes what is queued (an `-ERR`, say) and closes the connection. */
    fun close() {
        out.close()
    }

    /** More than maxPending bytes wait for this client: drop them and cut it off, as nats-server (no `-ERR`, the buffer is full). */
    fun slowConsumer() {
        if (out.abort()) {
            server.stats.slowConsumers.add(1)
            conn.closeResult() // called by a publisher's reader: it must not fail because the writer closed first
        }
    }

    /** Ends the reading for a drain: the reader stops at once, then the writer flushes and closes. */
    fun stopReading() {
        try {
            conn.setReadDeadline(now())
        } catch (e: GoError) {
            // closed already: its reader has ended or is ending
        }
    }

    val isClosed: Boolean get() = out.isClosed

    private fun handle(op: ClientOp) {
        when (op) {
            is Pub -> publish(op, -1)
            // a header size of 0 is no header block: nats-server sends such a message on as a MSG
            is HPub -> publish(op, if (op.headerSize > 0) op.headerSize else -1)
            is Sub -> subscribe(op)
            is Unsub -> unsubscribe(op)
            Ping -> ping()
            Pong -> pingsOut.store(0)
            is Connect -> connect(op)
            ClientOk -> {}
        }
    }

    private fun sendInfo() = out.frame(server.infoFrame(clientId = id, clientIp = remoteHost))

    private fun connect(op: Connect) {
        val info = parseConnectInfo(op.json)
        if (info.protocol < 0 || info.protocol > 1) throw ProtocolException("invalid client protocol", "protocol ${info.protocol}")
        if (info.noResponders && !info.headers) throw ProtocolException("no responders requires headers support", "no_responders without headers")
        if (!connected) {
            val granted = server.authenticator.authenticate(info) ?: throw ProtocolException(AUTHORIZATION_VIOLATION, "bad credentials")
            permissions = ClientPermissions.of(granted)
            authenticated.close()
            parser.expectConnect = false
        }
        verbose = info.verbose
        pedantic = info.pedantic
        echo = info.echo
        noResponders = info.noResponders
        protocol = info.protocol
        headers.store(info.headers)
        parser.acceptsHeaders = info.headers
        name = info.name
        lang = info.lang
        clientVersion = info.version
        connected = true
        if (verbose) out.frame(OK_FRAME)
    }

    private fun ping() {
        out.frame(PONG_FRAME)
        // nats-server answers the first PING after CONNECT of a client that knows async INFO (protocol 1) with an INFO as well
        if (connected && !firstPongSent) {
            firstPongSent = true
            if (protocol >= 1) out.frame(server.infoFrame(clientId = id, clientIp = remoteHost, connectInfo = true))
        }
    }

    private fun publish(op: Publish, headerSize: Int) {
        if (pedantic && !op.subject.isValidLiteralSubject()) out.err("Invalid Publish Subject")
        val perms = permissions
        if (perms != null && !perms.canPublish(op.subject)) {
            out.err(publishViolation(op.subject))
            return
        }
        if (verbose) out.frame(OK_FRAME)
        val streams = server.streams
        if (streams != null && op.subject.unsafeString().startsWith(API_PREFIX)) {
            streams.request(headers.load(), op.subject, op.reply, op.payload)
            return
        }
        var delivered = cache.match(op.subject).deliverEach { deliver(it, op, headerSize) }
        if (delivered > 0) server.stats.delivered(delivered, delivered * op.payload.size)
        if (streams != null && captureCache != null && streams.capture(captureCache.match(op.subject), op.subject, op.reply, headerSize, op.payload)) delivered++
        val reply = op.reply
        if (delivered == 0L && reply != null && noResponders) sendNoResponders(op.subject, reply)
    }

    /** Hands [op] to [sub]'s client; false when it is not for it (no echo, a deny rule, closed, its max reached). */
    private fun deliver(sub: Subscription, op: Publish, headerSize: Int): Boolean {
        val target = sub.client
        if (target === this && !echo) return false
        if (sub.filtered && target.permissions?.subscribe?.deniesMessage(op.subject) == true) return false
        val pending = target.enqueue(sub, op.subject, op.reply, headerSize, op.payload)
        if (pending < 0) return false
        // only here, on the path of a client's PUB: the server's own publishers call enqueue and never wait
        if (pending > target.out.stallAbove && target !== this) stallFor(target, pending)
        return true
    }

    /** Slows this producer down while [target] is behind; no lock is held while it waits. */
    private fun stallFor(target: Client, pending: Int) {
        if (stall.exhausted || isClosed || server.drainDeadlineNanos() != 0L) return
        val gate = target.out.stallGate() ?: return
        server.stats.stalledClients.add(1)
        stall.await(gate, pending >= limits.maxPending.bytes)
    }

    /**
     * Queues one message of [sub] for this client: a client's publish and the server's own messages (stream replies, consumer
     * deliveries) both come here. The bytes now pending for this client; -1 when it is closed or the subscription had its max.
     */
    fun enqueue(sub: Subscription, subject: ByteArray, reply: ByteArray?, headerSize: Int, payload: ByteArray): Int {
        val n = sub.claim()
        if (n < 0) return -1
        val pending = if (headerSize >= 0 && !headers.load()) {
            // a client without headers support gets the body only, as a MSG
            out.msg(subject, sub.sid, reply, -1, payload.view(headerSize))
        } else {
            out.msg(subject, sub.sid, reply, headerSize, payload)
        }
        if (pending < 0) return -1
        if (pending > limits.maxPending.bytes) slowConsumer()
        if (n == sub.max.load()) removeSubscription(sub)
        return pending
    }

    /** Whether this client reads headers (`HMSG`): the stream API answers "no messages" as a header status only then. */
    val acceptsHeaders: Boolean get() = headers.load()

    /** The 503 status that tells a requester nobody listens, to its own subscription of the reply subject. */
    private fun sendNoResponders(subject: ByteArray, reply: ByteArray) {
        val sub = server.sublist.match(reply).plain.firstOrNull { it.client === this } ?: return
        val head = ByteBuilder(64)
        head.append(NO_RESPONDERS_HEAD)
        head.append(subject)
        head.append(HEADER_END)
        out.msg(reply, sub.sid, null, head.length, head.bytes())
    }

    private fun subscribe(op: Sub) {
        val sid = op.sid.decodeToString()
        if (subsLock.withLock { subs.containsKey(sid) }) {
            // nats-server ignores a SUB with a sid that is in use
            if (verbose) out.frame(OK_FRAME)
            return
        }
        if (!op.subject.isValidSubject()) {
            out.err("Invalid Subject")
            return
        }
        val subject = op.subject.decodeToString()
        val queue = op.queue?.decodeToString()
        val perms = permissions
        if (perms != null && !perms.canSubscribe(subject)) {
            out.err(subscribeViolation(subject, queue))
            return
        }
        val max = limits.maxSubscriptions
        if (max > 0 && subscriptionCount >= max) {
            out.err("maximum subscriptions exceeded")
            return
        }
        // a wildcard subscription next to a deny rule checks each message (nats-server's deny filter)
        val filtered = perms != null && perms.subscribe.hasDeny && !op.subject.isValidLiteralSubject()
        val sub = Subscription(this, subject, queue, op.sid.copyOf(), filtered)
        subsLock.withLock { subs[sid] = sub }
        server.sublist.insert(sub.subject, sub.queue, sub)
        if (verbose) out.frame(OK_FRAME)
    }

    private fun unsubscribe(op: Unsub) {
        val sub = subsLock.withLock { subs[op.sid.unsafeString()] }
        if (verbose) out.frame(OK_FRAME)
        if (sub == null) return
        val max = op.max ?: 0
        if (max > 0 && max > sub.delivered.load()) sub.max.store(max.toLong()) else removeSubscription(sub)
    }

    /** Removes [sub] from this client and the trie; safe from any goroutine and more than once. */
    fun removeSubscription(sub: Subscription) {
        val removed = subsLock.withLock {
            val sid = sub.sidText
            (subs[sid] === sub).also { if (it) subs.remove(sid) }
        }
        if (removed) server.sublist.remove(sub.subject, sub.queue, sub)
    }

    private fun removeAllSubscriptions() {
        val all = subsLock.withLock { subs.values.toList().also { subs.clear() } }
        for (sub in all) server.sublist.remove(sub.subject, sub.queue, sub)
    }

    /** The subscriptions of this client, for monitoring, in sid order. */
    fun subscriptions(): List<Subscription> = subsLock.withLock { subs.values.sortedBy { it.sidText } }

    fun inCounts(): Pair<Long, Long> = Pair(inMsgs.load(), inBytes.load())

    fun lastActivity(): Long = lastIn.load()
}

private fun remoteAddress(conn: Conn): String = conn.remoteAddr()?.toString() ?: ""
