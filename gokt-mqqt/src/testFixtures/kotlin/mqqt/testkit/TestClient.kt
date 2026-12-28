package mqqt.testkit

import go.bufio.newReader
import go.net.Conn
import go.net.dial
import go.time.now
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.seconds
import go.time.Duration
import mqqt.codec.Ack
import mqqt.codec.ConnAck
import mqqt.codec.Connect
import mqqt.codec.Disconnect
import mqqt.codec.Packet
import mqqt.codec.PacketId
import mqqt.codec.PacketReader
import mqqt.codec.PingReq
import mqqt.codec.PingResp
import mqqt.codec.Properties
import mqqt.codec.ProtocolVersion
import mqqt.codec.PubAck
import mqqt.codec.PubComp
import mqqt.codec.PubRec
import mqqt.codec.PubRel
import mqqt.codec.Publish
import mqqt.codec.Qos
import mqqt.codec.ReasonCode
import mqqt.codec.RetainHandling
import mqqt.codec.SubAck
import mqqt.codec.Subscribe
import mqqt.codec.SubscriptionRequest
import mqqt.codec.UnsubAck
import mqqt.codec.Unsubscribe
import mqqt.codec.Will
import mqqt.codec.writePacket
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

@DslMarker
annotation class SessionDsl

/**
 * One MQTT client of a protocol test, speaking raw packets through the broker's own codec:
 * `client("c1") { connect(); subscribe("a/+", qos = 1); expectSubAck(1) }`. Every expectation waits [timeout] at most,
 * so a broken broker fails the test instead of hanging it; nothing sleeps for synchronisation.
 */
@SessionDsl
class TestClient(val conn: Conn, val clientId: String, var version: ProtocolVersion = ProtocolVersion.V311) {
    private val reader = PacketReader(newReader(conn))
    private val out = ByteBuilder(256)
    private var nextId = 0
    var timeout: Duration = 2.seconds

    init {
        reader.version = version
    }

    /** The next packet id this client uses (1, 2, ...). */
    fun nextPacketId(): PacketId {
        nextId = nextId % 65535 + 1
        return PacketId(nextId)
    }

    fun send(p: Packet) {
        out.clear()
        out.writePacket(p, version)
        conn.write(out.bytes())
    }

    /** Raw bytes, for malformed packets. */
    fun sendRaw(bytes: ByteArray) {
        conn.write(bytes)
    }

    fun receive(): Packet {
        conn.setReadDeadline(now().add(timeout))
        return reader.read()
    }


    // ---- receiving

    /** The next packet, which must be a [T]. */
    inline fun <reified T : Packet> expect(): T {
        val p = try {
            receive()
        } catch (e: Exception) {
            fail("$clientId: expected ${T::class.simpleName}, got ${e.message}")
        }
        return p as? T ?: fail("$clientId: expected ${T::class.simpleName}, got ${p.describe()}")
    }

    inline fun <reified T : Ack> expectAck(id: PacketId?, reason: ReasonCode): T {
        val a = expect<T>()
        id?.let { assertEquals(it.value, a.packetId.value, "$clientId: ${T::class.simpleName} packet id") }
        assertEquals(reason, a.reason, "$clientId: ${T::class.simpleName} reason")
        return a
    }

    // ---- CONNECT

    fun connect(
        clean: Boolean = true,
        keepAlive: Int = 60,
        username: String? = null,
        password: String? = null,
        will: Will? = null,
        properties: Properties? = null,
        expect: ReasonCode? = ReasonCode.Success,
        sessionPresent: Boolean? = null,
    ): ConnAck? {
        send(Connect(version, clientId, clean, keepAlive, username, password?.encodeToByteArray(), will, properties))
        if (expect == null) return null
        val ack = expect<ConnAck>()
        assertEquals(expect, ack.reason, "$clientId: CONNACK reason")
        sessionPresent?.let { assertEquals(it, ack.sessionPresent, "$clientId: session present") }
        return ack
    }

    fun will(topic: String, payload: String, qos: Int = 0, retain: Boolean = false, properties: Properties? = null): Will =
        Will(topic, payload.encodeToByteArray(), qosOf(qos), retain, properties)

    fun disconnect(reason: ReasonCode = ReasonCode.Success) {
        send(Disconnect(reason))
    }

    // ---- SUBSCRIBE / UNSUBSCRIBE

    fun subscribe(
        filter: String,
        qos: Int = 0,
        noLocal: Boolean = false,
        retainAsPublished: Boolean = false,
        retainHandling: RetainHandling = RetainHandling.SendOnSubscribe,
        properties: Properties? = null,
    ): PacketId {
        val id = nextPacketId()
        send(Subscribe(id, listOf(SubscriptionRequest(filter, qosOf(qos), noLocal, retainAsPublished, retainHandling)), properties))
        return id
    }

    fun subscribeAll(vararg filters: Pair<String, Int>): PacketId {
        val id = nextPacketId()
        send(Subscribe(id, filters.map { (f, q) -> SubscriptionRequest(f, qosOf(q)) }))
        return id
    }

    /** Expects a SUBACK with these return codes (granted QoS 0..2, 0x80 failure, or a 5.0 reason). */
    fun expectSubAck(vararg codes: Int): SubAck {
        val ack = expect<SubAck>()
        assertEquals(codes.toList(), ack.reasons.map { it.code }, "$clientId: SUBACK codes")
        return ack
    }

    fun unsubscribe(vararg filters: String): PacketId {
        val id = nextPacketId()
        send(Unsubscribe(id, filters.toList()))
        return id
    }

    fun expectUnsubAck(vararg codes: Int): UnsubAck {
        val ack = expect<UnsubAck>()
        assertEquals(codes.toList(), ack.reasons.map { it.code }, "$clientId: UNSUBACK codes")
        return ack
    }

    // ---- PUBLISH and its acknowledgements

    fun publish(
        topic: String,
        payload: String,
        qos: Int = 0,
        retain: Boolean = false,
        dup: Boolean = false,
        id: PacketId? = null,
        properties: Properties? = null,
    ): PacketId? {
        val q = qosOf(qos)
        val pid = if (q == Qos.AtMostOnce) null else id ?: nextPacketId()
        send(Publish(topic, payload.encodeToByteArray(), q, retain, dup, pid, properties))
        return pid
    }

    /** Expects a PUBLISH of [topic] with [payload]; [qos] / [retain] / [dup] are checked when given. Acks nothing. */
    fun expectPublish(topic: String, payload: String, qos: Int? = null, retain: Boolean? = null, dup: Boolean? = null): Publish {
        val p = expect<Publish>()
        assertEquals(topic, p.topic, "$clientId: PUBLISH topic")
        assertContentEquals(payload.encodeToByteArray(), p.payload, "$clientId: PUBLISH payload of ${p.topic}")
        qos?.let { assertEquals(it, p.qos.code, "$clientId: PUBLISH QoS of ${p.topic}") }
        retain?.let { assertEquals(it, p.retain, "$clientId: PUBLISH retain of ${p.topic}") }
        dup?.let { assertEquals(it, p.dup, "$clientId: PUBLISH dup of ${p.topic}") }
        return p
    }

    /** Expects a PUBLISH and completes its QoS flow (PUBACK, or PUBREC / PUBREL / PUBCOMP). */
    fun receiveAndAck(topic: String, payload: String, qos: Int? = null): Publish {
        val p = expectPublish(topic, payload, qos)
        ack(p)
        return p
    }

    fun ack(p: Publish) {
        val id = p.packetId ?: return
        when (p.qos) {
            Qos.AtMostOnce -> {}
            Qos.AtLeastOnce -> puback(id)
            Qos.ExactlyOnce -> {
                pubrec(id)
                expectPubRel(id)
                pubcomp(id)
            }
        }
    }

    fun puback(id: PacketId) = send(PubAck(id))
    fun pubrec(id: PacketId) = send(PubRec(id))
    fun pubrel(id: PacketId) = send(PubRel(id))
    fun pubcomp(id: PacketId) = send(PubComp(id))

    fun expectPubAck(id: PacketId? = null, reason: ReasonCode = ReasonCode.Success): PubAck = expectAck<PubAck>(id, reason)
    fun expectPubRec(id: PacketId? = null, reason: ReasonCode = ReasonCode.Success): PubRec = expectAck<PubRec>(id, reason)
    fun expectPubRel(id: PacketId? = null, reason: ReasonCode = ReasonCode.Success): PubRel = expectAck<PubRel>(id, reason)
    fun expectPubComp(id: PacketId? = null, reason: ReasonCode = ReasonCode.Success): PubComp = expectAck<PubComp>(id, reason)


    // ---- keep-alive, silence and the end of the connection

    fun ping() {
        send(PingReq)
        expect<PingResp>()
    }

    /** Expects that nothing arrives within [within]: proven with a PINGREQ round trip, which the broker answers in order. */
    fun expectNothing() {
        send(PingReq)
        expect<PingResp>()
    }

    /** Expects that the broker closes the connection (EOF or reset) within the timeout; a DISCONNECT (5.0) before it is returned. */
    fun expectClosed(): Disconnect? {
        var disconnect: Disconnect? = null
        while (true) {
            val p = try {
                receive()
            } catch (e: Exception) {
                val m = e.message ?: ""
                assertTrue(m.contains("EOF") || m.contains("closed") || m.contains("reset"), "$clientId: expected the connection to close, got '$m'")
                return disconnect
            }
            if (p is Disconnect) disconnect = p else fail("$clientId: expected the connection to close, got ${p.describe()}")
        }
    }

    /** Closes the TCP connection without DISCONNECT (an abrupt close: the will is sent). */
    fun drop() {
        conn.close()
    }
}

fun qosOf(code: Int): Qos = Qos.of(code) ?: fail("QoS $code")

fun Packet.describe(): String = when (this) {
    is Publish -> "PUBLISH(${topic}, qos=${qos.code}, retain=$retain, dup=$dup, id=$packetId, ${payload.size} bytes)"
    is Ack -> "$type(${packetId.value}, $reason)"
    is ConnAck -> "CONNACK($reason, sessionPresent=$sessionPresent)"
    is SubAck -> "SUBACK(${reasons.map { it.code }})"
    is Disconnect -> "DISCONNECT($reason)"
    else -> type.toString()
}

/** A client of a broker at [address] over TCP: the block runs with a connected [TestClient]. The connection stays open. */
fun client(address: String, id: String, version: ProtocolVersion = ProtocolVersion.V311, block: TestClient.() -> Unit = {}): TestClient {
    val c = TestClient(dial("tcp", address), id, version)
    c.block()
    return c
}

/** A short wait that is part of the protocol under test (keep-alive expiry), not a synchronisation. */
val keepAliveSlack: Duration get() = 300.milliseconds
