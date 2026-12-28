package mqqt.codec

/** A packet identifier of a QoS 1/2 PUBLISH, SUBSCRIBE or UNSUBSCRIBE: 1..65535 ([MQTT-2.3.1-1]). */
@JvmInline
value class PacketId(val value: Int) {
    override fun toString(): String = "#$value"
}

/** The MQTT control packets, one class per type: decoded by [PacketReader], written by [encode]. */
sealed class Packet {
    abstract val type: PacketType
}

/** The last will of a CONNECT (3.1.2.5 / 3.1.3.3). */
data class Will(
    val topic: String,
    val payload: ByteArray,
    val qos: Qos,
    val retain: Boolean,
    val properties: Properties? = null,
)

data class Connect(
    val version: ProtocolVersion,
    val clientId: String,
    /** Clean Session (3.1.1) / Clean Start (5.0). */
    val clean: Boolean,
    /** Seconds; 0 turns keep-alive off. */
    val keepAlive: Int,
    val username: String? = null,
    val password: ByteArray? = null,
    val will: Will? = null,
    val properties: Properties? = null,
) : Packet() {
    override val type: PacketType get() = PacketType.Connect
}

class ConnAck(
    val sessionPresent: Boolean,
    val reason: ReasonCode,
    val properties: Properties? = null,
) : Packet() {
    override val type: PacketType get() = PacketType.ConnAck
}

data class Publish(
    val topic: String,
    val payload: ByteArray,
    val qos: Qos = Qos.AtMostOnce,
    val retain: Boolean = false,
    val dup: Boolean = false,
    /** Present exactly when [qos] is above 0 ([MQTT-2.3.1-5]). */
    val packetId: PacketId? = null,
    val properties: Properties? = null,
) : Packet() {
    override val type: PacketType get() = PacketType.Publish
}

/** The four acknowledgements of the QoS 1/2 flows: a packet id, a reason (5.0) and properties (5.0). */
sealed class Ack : Packet() {
    abstract val packetId: PacketId
    abstract val reason: ReasonCode
    abstract val properties: Properties?
}

class PubAck(override val packetId: PacketId, override val reason: ReasonCode = ReasonCode.Success, override val properties: Properties? = null) : Ack() {
    override val type: PacketType get() = PacketType.PubAck
}

class PubRec(override val packetId: PacketId, override val reason: ReasonCode = ReasonCode.Success, override val properties: Properties? = null) : Ack() {
    override val type: PacketType get() = PacketType.PubRec
}

class PubRel(override val packetId: PacketId, override val reason: ReasonCode = ReasonCode.Success, override val properties: Properties? = null) : Ack() {
    override val type: PacketType get() = PacketType.PubRel
}

class PubComp(override val packetId: PacketId, override val reason: ReasonCode = ReasonCode.Success, override val properties: Properties? = null) : Ack() {
    override val type: PacketType get() = PacketType.PubComp
}

/** MQTT 5 retain handling of a subscription (3.8.3.1). */
enum class RetainHandling(val code: Int) {
    SendOnSubscribe(0), SendOnNewSubscribe(1), DoNotSend(2);

    companion object {
        fun of(code: Int): RetainHandling? = if (code in 0..2) entries[code] else null
    }
}

/** One topic filter of a SUBSCRIBE with its options (the options other than [qos] are MQTT 5). */
class SubscriptionRequest(
    val filter: String,
    val qos: Qos,
    val noLocal: Boolean = false,
    val retainAsPublished: Boolean = false,
    val retainHandling: RetainHandling = RetainHandling.SendOnSubscribe,
)

class Subscribe(val packetId: PacketId, val subscriptions: List<SubscriptionRequest>, val properties: Properties? = null) : Packet() {
    override val type: PacketType get() = PacketType.Subscribe
}

/** One reason per requested filter: the granted QoS ([ReasonCode.granted]) or a failure ([MQTT-3.9.3-1]). */
class SubAck(val packetId: PacketId, val reasons: List<ReasonCode>, val properties: Properties? = null) : Packet() {
    override val type: PacketType get() = PacketType.SubAck
}

class Unsubscribe(val packetId: PacketId, val filters: List<String>, val properties: Properties? = null) : Packet() {
    override val type: PacketType get() = PacketType.Unsubscribe
}

/** [reasons] is empty on 3.1.1 (the packet has no payload there). */
class UnsubAck(val packetId: PacketId, val reasons: List<ReasonCode> = emptyList(), val properties: Properties? = null) : Packet() {
    override val type: PacketType get() = PacketType.UnsubAck
}

object PingReq : Packet() {
    override val type: PacketType get() = PacketType.PingReq
}

object PingResp : Packet() {
    override val type: PacketType get() = PacketType.PingResp
}

class Disconnect(val reason: ReasonCode = ReasonCode.Success, val properties: Properties? = null) : Packet() {
    override val type: PacketType get() = PacketType.Disconnect
}

/** MQTT 5 only (3.15): enhanced authentication. */
class Auth(val reason: ReasonCode = ReasonCode.Success, val properties: Properties? = null) : Packet() {
    override val type: PacketType get() = PacketType.Auth
}
