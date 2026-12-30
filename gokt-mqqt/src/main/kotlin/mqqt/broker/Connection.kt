package mqqt.broker

import go.bufio.newReaderSize
import go.net.Conn
import go.net.closeResult
import go.time.Duration
import go.time.Time
import go.time.now
import kotlin.coroutines.cancellation.CancellationException
import gokotlin.concurrent.AtomicBoolean
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.onAfter
import gokotlin.concurrent.seconds
import mqqt.codec.Auth
import mqqt.codec.ConnAck
import mqqt.codec.Connect
import mqqt.codec.Disconnect
import mqqt.codec.Packet
import mqqt.codec.PacketException
import mqqt.codec.PacketReader
import mqqt.codec.PingReq
import mqqt.codec.PingResp
import mqqt.codec.ProtocolVersion
import mqqt.codec.PubAck
import mqqt.codec.PubComp
import mqqt.codec.PubRec
import mqqt.codec.PubRel
import mqqt.codec.Publish
import mqqt.codec.Qos
import mqqt.codec.ReasonCode
import mqqt.codec.SubAck
import mqqt.codec.Subscribe
import mqqt.codec.UnsubAck
import mqqt.codec.Unsubscribe
import mqqt.codec.Will
import mqqt.codec.writePacket
import mqqt.codec.Properties
import mqqt.codec.wireSize
import mqqt.codec.withTopicAlias
import mqqt.session.ClientInfo
import mqqt.session.Outlet
import mqqt.session.Session
import mqqt.topic.Subscription

/** Flush the write buffer at this size even while more packets are queued. */
private const val FLUSH_AT = 64 * 1024

/**
 * One client connection: the goroutine that runs [serve] reads and handles packets; a second goroutine writes. They talk
 * through a bounded channel ([offer] never blocks a publisher), `null` in it means "flush, then close".
 */
class Connection(private val broker: Broker, private val conn: Conn) : Outlet {
    private val limits = broker.options.limits
    private val reader = PacketReader(newReaderSize(conn, 4096), limits.maxPacketSize.bytes.toInt())
    private val outbound = Chan<Packet?>(limits.outboundQueue)
    private val quit = Chan<Unit>()
    private val writerDone = Chan<Unit>()
    private val closing = AtomicBoolean()

    /** The writer runs (or is about to): it flushes what is queued and closes the socket. */
    private val writing = AtomicBoolean()

    /** Closed when [serve] has returned: the session and the will are settled (a takeover waits for it). */
    val finished = Chan<Unit>()

    override var version: ProtocolVersion = ProtocolVersion.V311
        private set

    /** The reader's channel for [mqqt.store.Store.awaitCommit] (one wait at a time), reused (no channel per message). */
    internal val commits = Chan<Boolean>(1)

    /** The matches of the PUBLISH being routed, reused (no list per message). */
    internal val matches = mutableListOf<Subscription<Session>>()

    var info: ClientInfo = ClientInfo("", null, conn.remoteAddr().string(), ProtocolVersion.V311)
        private set
    var session: Session? = null
    private var will: Will? = null
    private var keepAlive: Duration = 0.milliseconds

    // 5.0 limits of the client (CONNECT properties)
    private var peerMaxPacket = Long.MAX_VALUE
    private var peerAliasMax = 0

    /** The client's Receive Maximum: how many QoS 1/2 messages may be in flight to it ([MQTT-3.3.4-9]). */
    var receiveMaximum = 65535
        private set

    /** The session expiry of the CONNECT in seconds (5.0; 0: the session ends with the connection). */
    var sessionExpiry = 0L

    /** 5.0 Request Problem Information: `false` forbids reason strings and user properties in acks ([MQTT-3.1.2-29]). */
    var problemInformation = true
        private set

    private val inAliases = mutableMapOf<Int, String>() // the reader's topic aliases
    private val outAliases = mutableMapOf<String, Int>() // the writer's (only the writer goroutine touches it)

    val remoteAddress: String get() = info.remoteAddress

    override fun offer(p: Packet): Boolean = enqueue(p)

    override fun fits(p: Publish): Boolean = p.wireSize(version.isV5) <= peerMaxPacket

    /** `null` is the end of the stream for the writer. */
    private fun enqueue(p: Packet?): Boolean {
        select {
            onSend(outbound, p) { return true }
            default { }
        }
        return false
    }

    /**
     * Queues a reply to this client's own packet (PUBACK, SUBACK, PINGRESP, ...): it must not be lost, so it waits for room.
     * Only the reader of this connection waits (a client that reads nothing slows down itself, nobody else); it is released
     * when the writer ends, which happens when the socket is closed. Messages of other clients go through [offer].
     */
    fun reply(p: Packet) {
        select {
            onSend(outbound, p) { }
            onReceive(writerDone) { }
        }
    }

    override fun overflow() {
        if (close(ReasonCode.QuotaExceeded)) broker.stats.slowDisconnects.add(1) // once, not for every message that follows
    }

    /**
     * Closes the connection once (later calls do nothing): on 5.0 with a [reason] a DISCONNECT goes out first. The writer
     * flushes what is queued, then closes the socket; with a full queue the socket is closed at once. `false` if it was closed already.
     */
    fun close(reason: ReasonCode?): Boolean {
        if (!closing.compareAndSwap(false, true)) return false
        if (reason != null && version.isV5) offer(serverDisconnect(reason))
        if (!enqueue(null)) conn.closeResult()
        return true
    }

    /** [close] for the stop of the broker: without a writer (no CONNECT yet) nothing else would end the read that waits. */
    internal fun stop() {
        close(ReasonCode.ServerShuttingDown)
        if (!writing.load()) conn.closeResult()
    }

    /**
     * The whole life of the connection; never throws (every failure ends the connection, the broker goes on), except for a
     * [CancellationException]. A failure that is no ordinary end of a connection is logged ([Broker.report]).
     */
    fun serve() {
        if (!broker.register(this)) { // the broker stops
            conn.closeResult()
            finished.close()
            return
        }
        var graceful = false
        var started = false
        try {
            conn.setReadDeadline(now().add(limits.connectTimeout))
            val first = reader.read()
            if (first !is Connect) return // [MQTT-3.1.0-1]
            version = first.version
            reader.version = first.version
            first.properties?.let { p ->
                p.maximumPacketSize?.let { peerMaxPacket = it }
                p.topicAliasMaximum?.let { peerAliasMax = it }
                p.receiveMaximum?.let { receiveMaximum = it }
                p.requestProblemInformation?.let { problemInformation = it != 0 }
            }
            val session = broker.connect(this, first) ?: return
            this.session = session
            info = ClientInfo(session.clientId, first.username, info.remoteAddress, version)
            will = first.will
            keepAlive = keepAliveDeadline(first.keepAlive)
            if (keepAlive == 0.milliseconds) conn.setReadDeadline(Time())
            started = true
            writing.store(true)
            kotlin.go { writeLoop() }
            broker.attached(this, session)
            graceful = readLoop(session)
        } catch (e: PacketException) {
            // the client's error, answered here or by closing: nothing to log
            if (!started && e.code == ReasonCode.UnsupportedProtocolVersion) refuseVersion(e.code) // [MQTT-3.1.2-2]
            else if (started && version.isV5) offer(serverDisconnect(e.code))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            broker.report("connection", remoteAddress, e)
        } finally {
            if (started) broker.disconnected(this, if (graceful) null else will)
            close(null)
            quit.close()
            if (started) {
                // the writer flushes what is queued; a client that reads nothing must not keep this goroutine forever
                select {
                    onReceive(writerDone) { }
                    onAfter(2.seconds) { conn.closeResult() }
                }
                writerDone.receiveOk()
            } else {
                conn.closeResult()
            }
            broker.unregister(this)
            finished.close()
        }
    }

    /** The CONNACK for a protocol level the broker does not know; the client may be gone already. */
    private fun refuseVersion(code: ReasonCode) {
        try {
            writeNow(ConnAck(false, code))
        } catch (e: GoError) {
            broker.report("connection", remoteAddress, e)
        }
    }

    /** Keep-alive x grace ([MQTT-3.1.2-24]: one and a half times), or the server's own keep-alive for a client that sends 0. */
    private fun keepAliveDeadline(seconds: Int): Duration {
        val s = if (seconds == 0) limits.serverKeepAlive ?: 0 else seconds
        return (s * 1000.0 * limits.keepAliveGrace).toLong().milliseconds
    }

    /** Reads until DISCONNECT (`true`) or an error (thrown). */
    private fun readLoop(session: Session): Boolean {
        while (true) {
            if (keepAlive > 0.milliseconds) conn.setReadDeadline(now().add(keepAlive))
            val p = reader.read()
            broker.stats.packetsReceived.add(1)
            broker.stats.bytesReceived.add(reader.lastSize.toLong())
            when (p) {
                is Publish -> broker.publish(this, session, resolveAlias(p))
                is PubAck -> session.complete(p.packetId, Qos.AtLeastOnce)
                is PubRec -> reply(if (session.released(p.packetId)) PubRel(p.packetId) else PubRel(p.packetId, ReasonCode.PacketIdentifierNotFound, unknownIdProperties()))
                is PubRel -> reply(if (session.releaseQos2(p.packetId)) PubComp(p.packetId) else PubComp(p.packetId, ReasonCode.PacketIdentifierNotFound, unknownIdProperties()))
                is PubComp -> session.complete(p.packetId, Qos.ExactlyOnce)
                is Subscribe -> broker.subscribe(this, session, p)
                is Unsubscribe -> broker.unsubscribe(this, session, p)
                PingReq -> reply(PingResp)
                is Disconnect -> {
                    p.properties?.sessionExpiry?.let { broker.expiryChanged(this, session, it) }
                    // 5.0: "disconnect with will message" keeps the will ([MQTT-3.14.4-3] otherwise discards it)
                    if (p.reason == ReasonCode.DisconnectWithWill) return false
                    return true
                }
                is Connect -> throw PacketException(ReasonCode.ProtocolError, "second CONNECT") // [MQTT-3.1.0-2]
                is Auth, is ConnAck, is SubAck, is UnsubAck, PingResp -> throw PacketException(ReasonCode.ProtocolError, "unexpected ${p.type}")
            }
        }
    }

    /** The 5.0 reason string of an ack for an unknown packet id, unless the client asked for none ([MQTT-3.1.2-29]). */
    private fun unknownIdProperties(): Properties? =
        if (problemInformation) Properties().apply { reasonString = ReasonCode.PacketIdentifierNotFound.text } else null

    /** Resolves the 5.0 topic alias of an inbound PUBLISH ([MQTT-3.3.2-8..12]). */
    private fun resolveAlias(p: Publish): Publish {
        val alias = p.properties?.topicAlias ?: return p
        if (alias == 0 || alias > broker.options.mqtt5.topicAliasMaximum) throw PacketException(ReasonCode.TopicAliasInvalid, "topic alias $alias")
        if (p.topic.isNotEmpty()) {
            inAliases[alias] = p.topic
            return p
        }
        val topic = inAliases[alias] ?: throw PacketException(ReasonCode.ProtocolError, "topic alias $alias is not set")
        return p.copy(topic = topic)
    }

    /** Writes queued packets, batching what is already in the queue into one write. */
    private fun writeLoop() {
        val buf = ByteBuilder(4096)
        try {
            while (true) {
                var end = false
                var stopping = false
                select {
                    onReceive(outbound) { p -> if (p == null) end = true else encode(buf, p) }
                    onReceive(quit) { stopping = true }
                }
                // take what else is queued without waiting (all of it when stopping), then write it at once
                while (!end && buf.length < FLUSH_AT) {
                    select {
                        onReceive(outbound) { p -> if (p == null) end = true else encode(buf, p) }
                        default { break }
                    }
                }
                if (buf.length > 0) {
                    conn.write(buf.bytes())
                    broker.stats.bytesSent.add(buf.length.toLong())
                    buf.clear()
                }
                if (end || stopping) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            broker.report("writer", remoteAddress, e) // the socket is gone, or a programming error: the reader sees the close
        } finally {
            conn.closeResult() // the reader may have closed it already: closing twice is an error, not a failure
            writerDone.close()
        }
    }

    private fun encode(buf: ByteBuilder, p: Packet) {
        buf.writePacket(if (p is Publish && peerAliasMax > 0) aliased(p) else p, version)
        broker.stats.packetsSent.add(1)
        if (p is Publish) broker.stats.messagesSent.add(1)
    }

    /**
     * A PUBLISH with a topic alias for a client that accepts them, as mochi-mqtt assigns them: a new topic gets the next
     * alias while there are free ones (topic and alias are sent), a known one is sent as alias with an empty topic.
     */
    private fun aliased(p: Publish): Publish {
        val known = outAliases[p.topic]
        val alias = known ?: if (outAliases.size < peerAliasMax) outAliases.size + 1 else return p
        if (known == null) outAliases[p.topic] = alias
        return p.copy(topic = if (known != null) "" else p.topic, properties = p.properties.withTopicAlias(alias))
    }

    /** Writes one packet directly (before the writer runs: a refused CONNECT). */
    fun writeNow(p: Packet) {
        val buf = ByteBuilder(16)
        buf.writePacket(p, version)
        conn.write(buf.bytes())
    }
}

/** A DISCONNECT of the server; an error carries its reason string, as mochi-mqtt sends it ([MQTT-3.14.2-1]). */
fun serverDisconnect(reason: ReasonCode): Disconnect =
    Disconnect(reason, if (reason.isError) Properties().apply { reasonString = reason.text } else null)
