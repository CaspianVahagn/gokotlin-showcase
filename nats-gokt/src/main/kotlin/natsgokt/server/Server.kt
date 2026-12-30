package natsgokt.server

import go.context.CancelFunc
import go.context.Context
import go.context.background
import go.crypto.rand.read
import go.encoding.hex.encodeToString
import go.errors.`is`
import go.net.Listener
import go.net.errClosed
import go.net.listen
import go.runtime.version
import go.sync.Mutex
import go.time.Time
import go.time.now
import go.time.unix
import kotlin.coroutines.cancellation.CancellationException
import gokotlin.concurrent.*
import natsgokt.auth.Authenticator
import natsgokt.config.ServerOptions
import natsgokt.protocol.ServerInfo
import natsgokt.stream.Broker
import natsgokt.stream.Streams
import natsgokt.subject.MatchCache
import natsgokt.subject.MatchResult
import natsgokt.subject.Sublist

const val VERSION = "0.1.0"

/** Totals over all clients (atomics: every reader and writer adds to them). */
class Stats {
    val inMsgs = AtomicLong()
    val inBytes = AtomicLong()
    val outMsgs = AtomicLong()
    val outBytes = AtomicLong()
    val connections = AtomicLong()
    val totalConnections = AtomicLong()
    val slowConsumers = AtomicLong()

    /** Times a producer waited at a stall gate. */
    val stalledClients = AtomicLong()

    /** Bytes written to the network (frames included). */
    val written = AtomicLong()

    fun received(msgs: Long, bytes: Long) {
        inMsgs.add(msgs)
        inBytes.add(bytes)
    }

    /** Messages handed to subscribers by one publish, and their payload bytes. */
    fun delivered(msgs: Long, bytes: Long) {
        outMsgs.add(msgs)
        outBytes.add(bytes)
    }

    fun sent(bytes: Long) {
        written.add(bytes)
    }
}

/**
 * A NATS server: accepts clients on [ServerOptions.address] and routes their messages through one subscription trie.
 * [serve] runs it until its context ends; [start] runs it in the background (tests, embedding).
 */
class Server(val options: ServerOptions) : Broker {
    val id: String = newServerId()
    val sublist = Sublist<Subscription>()
    val stats = Stats()
    val authenticator = Authenticator(options.auth)
    val startedAt: Time = now()

    /** The durable streams, when the options have a `store`; opening it opens (and migrates) the SQLite file. */
    val streams: Streams? = options.store?.let { Streams(this, it) }

    /** Where [report] writes its lines; `internal` for the tests. */
    internal var log: (String) -> Unit = { println(it) }

    private val lock = Mutex()
    private val clients = HashMap<Long, Client>()
    private val nextClientId = AtomicLong()
    private var port = options.port

    /** 0 while serving; during a drain the Unix nanos by which the writers must have flushed. */
    private val drainDeadline = AtomicLong()

    /** Binds the client port; port 0 picks a free one. */
    fun listen(): Listener = listen("tcp", options.address).also { port = it.addr().toString().substringAfterLast(':').toInt() }

    /**
     * Serves clients from [listener] (and monitoring from [monitor], if given) until [ctx] is done, then drains: no new clients, a
     * lame-duck `INFO` to everyone, the reading stops, the writers flush within drainTimeout. Returns when every goroutine of the
     * server has ended; all of them belong to one [group], so none is left behind.
     */
    fun serve(ctx: Context, listener: Listener, monitor: Listener? = null) {
        group(ctx) { gctx ->
            val http = monitor?.let { Monitor(this@Server).httpServer() }
            go {
                select { onDone(gctx) {} }
                listener.close()
                http?.close()
                drain()
            }
            if (http != null) go { http.serveUntilClosed(monitor) }
            streams?.let { go { it.run(gctx) } }
            go {
                val pause = AcceptPause()
                while (true) {
                    val conn = try {
                        listener.accept()
                    } catch (e: GoError) {
                        if (gctx.err() != null || `is`(e, errClosed)) break
                        pause.after(e, gctx)
                        continue
                    }
                    pause.reset()
                    val client = Client(this@Server, conn, nextClientId.add(1))
                    go { client.runReader() }
                    go { client.runWriter() }
                    go { client.runKeeper() }
                }
            }
        }
    }

    /**
     * Publishes a message from inside the server (stream replies, consumer deliveries) with the routing of a client's `PUB`;
     * [headerSize] -1 for a plain message. The number of subscriptions that took it.
     */
    override fun publishInternal(subject: ByteArray, reply: ByteArray?, headerSize: Int, payload: ByteArray): Long =
        route(sublist.match(subject), subject, reply, headerSize, payload)

    override fun publisher(): (ByteArray, ByteArray?, Int, ByteArray) -> Long {
        val cache = MatchCache(sublist)
        return { subject, reply, headerSize, payload -> route(cache.match(subject), subject, reply, headerSize, payload) }
    }

    private fun route(match: MatchResult<Subscription>, subject: ByteArray, reply: ByteArray?, headerSize: Int, payload: ByteArray): Long {
        val delivered = match.deliverEach { it.client.enqueue(it, subject, reply, headerSize, payload) >= 0 }
        if (delivered > 0) stats.delivered(delivered, delivered * payload.size)
        return delivered
    }

    override fun hasInterest(subject: ByteArray): Boolean = !sublist.match(subject).isEmpty

    private fun drain() {
        drainDeadline.store(now().add(options.drainTimeout).unixNano())
        val all = clients()
        val ldm = infoFrame(ldm = true)
        for (c in all) c.out.frame(ldm)
        for (c in all) c.stopReading()
    }

    /** Listens now and serves in the background; the [RunningServer] knows the address and stops it. */
    fun start(): RunningServer {
        val listener = listen()
        val monitor = options.httpPort?.let { listen("tcp", "${options.host}:$it") }
        val (ctx, cancel) = background().withCancel()
        val running = RunningServer(this, listener.addr().toString(), monitor?.addr()?.toString(), cancel)
        // a bare goroutine: an exception would end the process, so it is kept for shutdown() to throw
        kotlin.go {
            try {
                serve(ctx, listener, monitor)
            } catch (e: Exception) {
                running.failure = e
            } finally {
                running.done.close()
            }
        }
        return running
    }

    /** Registers [client], or false when maxConnections are connected (and during a drain). */
    fun admit(client: Client): Boolean {
        val admitted = lock.withLock {
            (drainDeadline.load() == 0L && clients.size < options.limits.maxConnections).also { if (it) clients[client.id] = client }
        }
        if (admitted) {
            stats.connections.add(1)
            stats.totalConnections.add(1)
        }
        return admitted
    }

    fun removeClient(client: Client) {
        val removed = lock.withLock { clients.remove(client.id) != null }
        if (removed) stats.connections.add(-1)
    }

    fun clients(): List<Client> = lock.withLock { clients.values.sortedBy { it.id } }

    /** The deadline of a write now: writeDeadline from now, or the end of the drain. */
    // `inline` keeps the `Time` value on the caller's stack: a plain function returns a Go struct through a pointer,
    // which would be a heap allocation on every write.
    @Suppress("NOTHING_TO_INLINE")
    inline fun writeDeadline(): Time {
        val drainEnd = drainDeadlineNanos()
        return if (drainEnd != 0L) unix(0, drainEnd) else now().add(options.limits.writeDeadline)
    }

    /** 0 while serving; during a drain the Unix nanos by which the writers must have flushed. */
    fun drainDeadlineNanos(): Long = drainDeadline.load()

    /** The `INFO` line for a client, the async one after its first `PING` ([connectInfo]) or the lame-duck one ([ldm]). */
    fun infoFrame(clientId: Long = 0, clientIp: String = "", connectInfo: Boolean = false, ldm: Boolean = false): ByteArray {
        val info = ServerInfo(
            serverId = id,
            serverName = options.serverName.ifEmpty { id },
            version = VERSION,
            go = version(),
            host = options.host,
            port = port,
            maxPayload = options.limits.maxPayload.bytes.toInt(),
            clientId = clientId,
            clientIp = clientIp,
            authRequired = authenticator.required,
            connectInfo = connectInfo,
            ldm = ldm,
        )
        return "INFO ${info.toJsonText()}\r\n".encodeToByteArray()
    }
}

/** A server running in the background; [shutdown] drains it and waits until every goroutine has ended. */
class RunningServer(
    val server: Server,
    val address: String,
    val monitorAddress: String?,
    private val cancel: CancelFunc,
) {
    internal val done = Chan<Unit>()

    /** Set by the serving goroutine before it closes [done]; the channel close orders the write before [shutdown]'s read. */
    internal var failure: Exception? = null

    val url: String get() = "nats://$address"

    /** Drains and stops the server; throws what made [Server.serve] fail, if anything did. */
    fun shutdown() {
        cancel()
        done.receive()
        failure?.let { throw it }
    }
}

/**
 * The wait after a failed `accept` (no file descriptor is free, say), as nats-server's: 10 ms, doubling up to 1 s, so that
 * a lasting failure does not occupy a core. A successful `accept` starts it over.
 */
private class AcceptPause {
    private var millis = 10L

    fun reset() {
        millis = 10L
    }

    /** Logs [error] and waits; the wait ends at once when [ctx] is done. */
    fun after(error: GoError, ctx: Context) {
        println("nats-gokt: accept failed, next try in ${millis}ms: ${error.message}")
        select {
            onDone(ctx) {}
            onAfter(millis.milliseconds) {}
        }
        millis = minOf(millis * 2, 1000L)
    }
}

/**
 * A goroutine of the server's group must not end the group: a failure ends only its client, with a log line when it is no
 * ordinary end of a connection ([report]). A [CancellationException] is passed on.
 */
private inline fun Client.guarded(block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        server.report(this, e)
        close()
    }
}

fun Client.runReader() = guarded { readLoop() }

fun Client.runWriter() = guarded { writeLoop() }

fun Client.runKeeper() = guarded { keepAliveLoop() }

private fun newServerId(): String {
    val bytes = ByteArray(16)
    read(bytes)
    return "N" + encodeToString(bytes).uppercase()
}
