package natsgokt.stream

import go.database.sql.DB
import go.strings.split
import go.sync.Mutex
import go.time.newTicker
import go.time.now
import gokotlin.concurrent.*
import gokotlin.sql.*
import natsgokt.config.ConfigException
import natsgokt.config.ConsumerConfig
import natsgokt.config.StartPosition
import natsgokt.config.StoreOptions
import natsgokt.config.StreamConfig
import natsgokt.config.problems
import natsgokt.subject.MatchCache
import natsgokt.subject.MatchResult
import natsgokt.subject.Sublist

/** What the streams need from the server (an interface: the server package imports this one). */
interface Broker {
    /** Routes a message from inside the server as a client's `PUB` would; the number of subscriptions that took it. */
    fun publishInternal(subject: ByteArray, reply: ByteArray?, headerSize: Int, payload: ByteArray): Long

    /**
     * [publishInternal] with its own match cache, for one goroutine that publishes to the same subjects again and again (the
     * PubAcks of one publisher, the messages of one pull): no allocation on a hit.
     */
    fun publisher(): (subject: ByteArray, reply: ByteArray?, headerSize: Int, payload: ByteArray) -> Long

    /** Whether anyone subscribes to [subject] (a push consumer waits for interest). */
    fun hasInterest(subject: ByteArray): Boolean
}

/** One stream: its config, the sequence numbers (assigned in memory, committed by the writer) and its consumers. */
class Stream(val config: StreamConfig, lastSeq: Long) {
    val name: String get() = config.name

    private val lock = Mutex()
    private var lastSeq = lastSeq
    private val consumers = HashMap<String, Consumer>()

    /** The highest sequence on disk: consumers hand out nothing above it. */
    val committedSeq = AtomicLong().also { it.store(lastSeq) }

    /** Assigns the next sequence and queues the message, under the lock so that sequences reach the writer in order. */
    fun append(writer: StoreWriter, subject: String, headerSize: Int, data: ByteArray, ts: Long, reply: ByteArray?): Boolean = lock.withLock {
        val ok = writer.submit(Append(this, lastSeq + 1, subject, headerSize, data, ts, reply))
        if (ok) lastSeq++
        ok
    }

    fun lastAssigned(): Long = lock.withLock { lastSeq }

    fun consumer(name: String): Consumer? = lock.withLock { consumers[name] }

    fun consumers(): List<Consumer> = lock.withLock { consumers.values.sortedBy { it.name } }

    fun addConsumer(c: Consumer) = lock.withLock { consumers[c.name] = c }

    fun removeConsumer(name: String): Boolean = lock.withLock { consumers.remove(name) != null }
}

/**
 * The durable streams of one server: capture of published messages, the `$GS.*` API, consumers, and the goroutines that write
 * (the [StoreWriter]) and push (the dispatcher). The streams declared in the configuration are created at start if they are not in
 * the file yet; the file's state wins for those that are.
 */
class Streams(private val broker: Broker, private val options: StoreOptions) : CommitListener {
    private val db: DB = openStore(options.path)
    /** Reads a run of consecutive deliveries: prepared once, the file is closed with its statements. */
    private val selectMessages = db.prepare("SELECT seq, header_size, data FROM messages WHERE stream = ? AND seq BETWEEN ? AND ? ORDER BY seq")
    private val writer = StoreWriter(db, options, this)
    private val lock = Mutex()
    private val streams = HashMap<String, Stream>()
    /** The writer goroutine's own: PubAcks and store errors. */
    private val replyToPublisher = broker.publisher()
    /** The subjects the streams capture; each client's reader matches it through its own [MatchCache] (no allocation on a hit). */
    val capturing = Sublist<Stream>()

    /** Kicked after a commit or an ack: the dispatcher looks at the push consumers. */
    private val wake = Chan<Unit>(1)

    init {
        load()
        for (config in options.streams) {
            if (stream(config.name) == null) createStream(config)
            val s = stream(config.name)!!
            for (c in config.consumers) if (s.consumer(c.name) == null) createConsumer(s, c)
        }
    }

    /** The writer and the dispatcher, until [ctx] is done; then the file is closed. */
    fun run(ctx: go.context.Context) {
        try {
            group(ctx) { g ->
                go { writer.run(g) }
                go { dispatch(g) }
            }
        } finally {
            db.close()
        }
    }

    fun stream(name: String): Stream? = lock.withLock { streams[name] }

    fun streams(): List<Stream> = lock.withLock { streams.values.sortedBy { it.name } }

    // ---- capture ---------------------------------------------------------------------------------------------------------------

    /** Stores a published message in the stream that [match] (of [capturing]) names; true when one did (it counts as delivered). */
    fun capture(match: MatchResult<Stream>, subject: ByteArray, reply: ByteArray?, headerSize: Int, payload: ByteArray): Boolean {
        if (match.plain.isEmpty()) return false
        val stream = match.plain[0]
        val ts = now().unixNano()
        // the parser's buffer is reused for the next op: the message is copied once, here
        val data = payload.copyOf()
        val text = subject.decodeToString()
        val replyCopy = reply?.copyOf()
        return stream.append(writer, text, headerSize, data, ts, replyCopy)
    }

    override fun committed(batch: List<StoreOp>) {
        for (op in batch) {
            if (op !is Append) continue
            if (op.seq > op.stream.committedSeq.load()) op.stream.committedSeq.store(op.seq)
            op.reply?.let { replyToPublisher(it, null, -1, toJson(PubAck(op.stream.name, op.seq))) }
        }
        kick()
    }

    override fun failed(batch: List<StoreOp>, error: GoError) {
        println("nats-gokt: store commit failed: ${error.message}")
        for (op in batch) {
            if (op is Append) op.reply?.let { replyToPublisher(it, null, -1, toJson(ApiError("store: ${error.message}"))) }
        }
    }

    private fun kick() {
        select {
            onSend(wake, Unit) {}
            default {}
        }
    }

    // ---- API ---------------------------------------------------------------------------------------------------------------------

    /** A `$GS.*` message: an ack, or an API request answered on [reply]. Runs in the reader of the client that sent it. */
    fun request(acceptsHeaders: Boolean, subject: ByteArray, reply: ByteArray?, body: ByteArray) {
        // strings.Split allocates its result once; split(Char) would grow a list step by step.
        val tokens = split(subject.decodeToString(), ".")
        if (tokens.size == 6 && tokens[1] == "ACK") {
            ack(tokens[2], tokens[3], tokens[4].toLongOrNull() ?: return, body)
            reply?.let { broker.publishInternal(it, null, -1, NO_BYTES) }
            return
        }
        if (reply == null) return
        val response: ByteArray = try {
            when {
                tokens.size == 4 && tokens[1] == "STREAM" -> streamApi(tokens[2], tokens[3], body)
                tokens.size == 5 && tokens[1] == "CONSUMER" && tokens[2] == "NEXT" -> {
                    next(acceptsHeaders, tokens[3], tokens[4], reply, body)
                    return
                }
                tokens.size == 5 && tokens[1] == "CONSUMER" -> consumerApi(tokens[2], tokens[3], tokens[4], body)
                else -> throw ApiException("unknown API subject '${subject.decodeToString()}'")
            }
        } catch (e: ApiException) {
            toJson(ApiError(e.message ?: "error"))
        } catch (e: ConfigException) {
            toJson(ApiError(e.problems.joinToString("; ")))
        }
        broker.publishInternal(reply, null, -1, response)
    }

    private fun streamApi(op: String, name: String, body: ByteArray): ByteArray = when (op) {
        "CREATE" -> {
            val config = parseJson(body, StreamRequest()).toConfig(name)
            if (stream(name) == null) createStream(config) else if (stream(name)!!.config != config) throw ApiException("stream '$name' exists with another config")
            toJson(info(stream(name)!!))
        }
        "INFO" -> toJson(info(stream(name) ?: throw ApiException("no stream '$name'")))
        "DELETE" -> {
            deleteStream(name)
            toJson(Deleted())
        }
        else -> throw ApiException("unknown stream operation '$op'")
    }

    private fun consumerApi(op: String, streamName: String, name: String, body: ByteArray): ByteArray {
        val s = stream(streamName) ?: throw ApiException("no stream '$streamName'")
        return when (op) {
            "CREATE" -> {
                val config = parseJson(body, ConsumerRequest()).toConfig(name)
                val existing = s.consumer(name)
                if (existing == null) createConsumer(s, config) else if (existing.config != config) throw ApiException("consumer '$name' exists with another config")
                toJson(info(s.consumer(name)!!))
            }
            "INFO" -> toJson(info(s.consumer(name) ?: throw ApiException("no consumer '$name' in '$streamName'")))
            "DELETE" -> {
                if (!s.removeConsumer(name)) throw ApiException("no consumer '$name' in '$streamName'")
                db.transaction {
                    exec("DELETE FROM consumers WHERE stream = ? AND name = ?", streamName, name)
                    exec("DELETE FROM acks WHERE stream = ? AND consumer = ?", streamName, name)
                }
                toJson(Deleted())
            }
            else -> throw ApiException("unknown consumer operation '$op'")
        }
    }

    /** A pull: up to `batch` messages to [reply]; none available is a `404` status (headers) or nothing. */
    private fun next(acceptsHeaders: Boolean, streamName: String, name: String, reply: ByteArray, body: ByteArray) {
        val consumer = try {
            stream(streamName)?.consumer(name) ?: throw ApiException("no consumer '$name' in '$streamName'")
        } catch (e: ApiException) {
            broker.publishInternal(reply, null, -1, toJson(ApiError(e.message ?: "")))
            return
        }
        val batch = runCatching { parseJson(body, NextRequest()).batch }.getOrDefault(1).coerceIn(1, 4096)
        val sent = deliver(consumer, consumer.take(batch, now().unixNano()), reply)
        if (sent == 0 && acceptsHeaders) broker.publishInternal(reply, null, NO_MESSAGES.size, NO_MESSAGES)
    }

    private fun ack(streamName: String, name: String, seq: Long, body: ByteArray) {
        val consumer = stream(streamName)?.consumer(name) ?: return
        val kind = when (body.decodeToString().trim()) {
            "", "+ACK" -> AckKind.Ack
            "-NAK" -> AckKind.Nak
            "+TERM" -> AckKind.Term
            else -> return
        }
        if (consumer.ack(seq, kind)) writer.submit(Acked(consumer, seq))
        kick()
    }

    // ---- delivery ----------------------------------------------------------------------------------------------------------------

    /** Reads [deliveries] from the file and publishes them to [target]; the number published. */
    private fun deliver(consumer: Consumer, deliveries: List<Delivery>, target: ByteArray): Int {
        val publish = broker.publisher()
        var sent = 0
        var next = 0
        while (next < deliveries.size) {
            // one query per run of consecutive sequences: a pull of new messages is one run
            var end = next + 1
            while (end < deliveries.size && deliveries[end].seq == deliveries[end - 1].seq + 1) end++
            val rows = selectMessages.query(consumer.stream.name, deliveries[next].seq, deliveries[end - 1].seq)
            try {
                while (rows.next()) {
                    var seq = 0L
                    var headerSize = 0L
                    var data = ByteArray(0)
                    rows.scan(ptr(seq), ptr(headerSize), ptr(data))
                    while (deliveries[next].seq < seq) consumer.forget(deliveries[next++].seq) // removed by retention
                    publish(target, consumer.ackSubject(deliveries[next++]), headerSize.toInt(), data)
                    sent++
                }
                rows.err()?.let { throw it }
            } finally {
                rows.close()
            }
            while (next < end) consumer.forget(deliveries[next++].seq)
        }
        return sent
    }

    /** Pushes to the push consumers (on a commit, an ack, every 50 ms for ack waits) and expires old messages every second. */
    private fun dispatch(ctx: go.context.Context) {
        val ticker = newTicker(50.milliseconds)
        var lastExpire = 0L
        try {
            var stopping = false
            while (!stopping) {
                select {
                    onDone(ctx) { stopping = true }
                    onReceive(wake) {}
                    onReceive(ticker.c) {}
                }
                if (stopping) break
                val nowNanos = now().unixNano()
                for (s in streams()) {
                    for (c in s.consumers()) {
                        val subject = c.config.deliverSubject ?: continue
                        val target = subject.encodeToByteArray()
                        if (c.hasWork(nowNanos) && broker.hasInterest(target)) deliver(c, c.take(c.config.maxInFlight, nowNanos), target)
                    }
                }
                if (nowNanos - lastExpire > 1.seconds.toLong()) {
                    lastExpire = nowNanos
                    for (s in streams()) if (s.config.maxAge.toLong() > 0) writer.submit(Expire(s, nowNanos - s.config.maxAge.toLong()))
                }
            }
        } finally {
            ticker.stop()
        }
    }

    // ---- management --------------------------------------------------------------------------------------------------------------

    private fun load() {
        val rows = db.queryAll("SELECT name, config, last_seq FROM streams ORDER BY name") {
            var name = ""
            var config = ""
            var lastSeq = 0L
            scan(ptr(name), ptr(config), ptr(lastSeq))
            Triple(name, config, lastSeq)
        }
        for ((name, config, lastSeq) in rows) register(Stream(parseJson(config.encodeToByteArray(), StreamRequest()).toConfig(name), lastSeq))
        for (s in streams()) {
            val consumers = db.queryAll("SELECT name, config, next_seq, ack_floor FROM consumers WHERE stream = ? ORDER BY name", s.name) {
                var name = ""
                var config = ""
                var next = 0L
                var floor = 0L
                scan(ptr(name), ptr(config), ptr(next), ptr(floor))
                ConsumerRow(name, config, next, floor)
            }
            for (row in consumers) {
                val acked = db.queryAll("SELECT seq FROM acks WHERE stream = ? AND consumer = ? ORDER BY seq", s.name, row.name) {
                    var seq = 0L
                    scan(ptr(seq))
                    seq
                }
                val config = parseJson(row.config.encodeToByteArray(), ConsumerRequest()).toConfig(row.name)
                s.addConsumer(Consumer(s, config, row.nextSeq, row.ackFloor, acked))
            }
        }
    }

    private class ConsumerRow(val name: String, val config: String, val nextSeq: Long, val ackFloor: Long)

    private fun register(s: Stream) {
        lock.withLock { streams[s.name] = s }
        for (subject in s.config.subjects) capturing.insert(subject, null, s)
    }

    private fun createStream(config: StreamConfig) {
        val problems = config.copy(consumers = emptyList()).problems()
        if (problems.isNotEmpty()) throw ConfigException(problems)
        for (other in streams()) for (a in other.config.subjects) for (b in config.subjects) {
            if (subjectsCollide(a, b)) throw ApiException("subject '$b' overlaps '$a' of stream '${other.name}'")
        }
        db.exec("INSERT INTO streams (name, config, last_seq) VALUES (?, ?, 0)", config.name, toJson(config.toRequest()).decodeToString())
        register(Stream(config.copy(consumers = emptyList()), 0))
    }

    private fun deleteStream(name: String) {
        val s = lock.withLock { streams.remove(name) } ?: throw ApiException("no stream '$name'")
        for (subject in s.config.subjects) capturing.remove(subject, null, s)
        db.transaction {
            exec("DELETE FROM messages WHERE stream = ?", name)
            exec("DELETE FROM acks WHERE stream = ?", name)
            exec("DELETE FROM consumers WHERE stream = ?", name)
            exec("DELETE FROM streams WHERE name = ?", name)
        }
    }

    private fun createConsumer(s: Stream, config: ConsumerConfig) {
        val problems = config.problems(s.name)
        if (problems.isNotEmpty()) throw ConfigException(problems)
        val last = s.lastAssigned()
        val next = when (val start = config.start) {
            StartPosition.All -> db.queryValue<Long>("SELECT COALESCE(MIN(seq), ?) FROM messages WHERE stream = ?", last + 1, s.name)
            StartPosition.New -> last + 1
            is StartPosition.AtSequence -> start.seq
            is StartPosition.AtTime ->
                db.queryValue<Long>("SELECT COALESCE(MIN(seq), ?) FROM messages WHERE stream = ? AND ts >= ?", last + 1, s.name, start.unixNanos)
        }
        db.exec(
            "INSERT INTO consumers (stream, name, config, next_seq, ack_floor) VALUES (?, ?, ?, ?, ?)",
            s.name, config.name, toJson(config.toRequest()).decodeToString(), next, next - 1,
        )
        s.addConsumer(Consumer(s, config, next, next - 1, emptyList()))
        kick()
    }

    private fun info(s: Stream): StreamInfo {
        val (messages, bytes, first) = db.queryFirst("SELECT COUNT(*), COALESCE(SUM(length(data)), 0), COALESCE(MIN(seq), 0) FROM messages WHERE stream = ?", s.name) {
            var count = 0L
            var size = 0L
            var min = 0L
            scan(ptr(count), ptr(size), ptr(min))
            Triple(count, size, min)
        }
        val c = s.config
        return StreamInfo(s.name, c.subjects, c.maxAge.toLong(), c.maxMsgs, c.maxBytes.bytes, messages, bytes, first, s.committedSeq.load(), s.consumers().map { it.name })
    }

    private fun info(c: Consumer): ConsumerInfo {
        val (next, floor) = c.position()
        val k = c.config
        return ConsumerInfo(c.stream.name, c.name, k.deliverSubject ?: "", k.ackWait.toLong(), k.maxDeliver, k.maxInFlight, k.start.text(), next, floor, c.inFlight)
    }
}

private val NO_BYTES = ByteArray(0)
private val NO_MESSAGES = "NATS/1.0 404 No Messages\r\n\r\n".encodeToByteArray()

/** True when some literal subject matches both filters. */
fun subjectsCollide(a: String, b: String): Boolean {
    val x = a.split('.')
    val y = b.split('.')
    for (i in 0 until minOf(x.size, y.size)) {
        if (x[i] == ">" || y[i] == ">") return true
        if (x[i] != "*" && y[i] != "*" && x[i] != y[i]) return false
    }
    return x.size == y.size
}
