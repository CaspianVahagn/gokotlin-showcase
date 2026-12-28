package mqqt.codec

/** The control packet types of MQTT (the high nibble of the fixed header), 3.1.1 section 2.2.1 and 5.0 section 2.1.2. */
enum class PacketType(val code: Int) {
    Connect(1), ConnAck(2), Publish(3), PubAck(4), PubRec(5), PubRel(6), PubComp(7),
    Subscribe(8), SubAck(9), Unsubscribe(10), UnsubAck(11), PingReq(12), PingResp(13), Disconnect(14), Auth(15);

    /** The flags of the fixed header that this type must carry ([MQTT-2.2.2-1]); PUBLISH carries its own (dup, qos, retain). */
    val requiredFlags: Int get() = if (this == PubRel || this == Subscribe || this == Unsubscribe) 2 else 0

    companion object {
        fun of(code: Int): PacketType? = if (code in 1..15) entries[code - 1] else null
    }
}

/** Quality of service of a PUBLISH or a subscription. */
enum class Qos(val code: Int) {
    AtMostOnce(0), AtLeastOnce(1), ExactlyOnce(2);

    companion object {
        fun of(code: Int): Qos? = if (code in 0..2) entries[code] else null
    }
}

/** The smaller of two QoS levels: a message goes out at the subscription's granted QoS at most ([MQTT-3.8.4-6]). */
fun minOf(a: Qos, b: Qos): Qos = if (a.code <= b.code) a else b

/** The protocol levels this broker speaks; 3 (MQTT 3.1) is out of scope. */
enum class ProtocolVersion(val level: Int) {
    V311(4), V5(5);

    val isV5: Boolean get() = this == V5

    companion object {
        fun of(level: Int): ProtocolVersion? = when (level) {
            4 -> V311
            5 -> V5
            else -> null
        }
    }
}

/**
 * The MQTT 5.0 reason codes (section 2.4). The 3.1.1 CONNACK return codes and SUBACK return codes are derived from them
 * ([v3ConnAckCode], the SUBACK codes 0x00..0x02 and 0x80 are the same bytes in both versions). [text] is the reason string
 * the broker sends with an error in a 5.0 CONNACK or DISCONNECT (mochi-mqtt's wording).
 */
enum class ReasonCode(val code: Int, val text: String) {
    Success(0x00, "success"),
    GrantedQos1(0x01, "granted qos 1"),
    GrantedQos2(0x02, "granted qos 2"),
    DisconnectWithWill(0x04, "disconnect with will"),
    NoMatchingSubscribers(0x10, "no matching subscribers"),
    NoSubscriptionExisted(0x11, "no subscription existed"),
    ContinueAuthentication(0x18, "continue authentication"),
    ReAuthenticate(0x19, "re authenticate"),
    UnspecifiedError(0x80, "unspecified error"),
    MalformedPacket(0x81, "malformed packet"),
    ProtocolError(0x82, "protocol violation"),
    ImplementationSpecificError(0x83, "implementation specific error"),
    UnsupportedProtocolVersion(0x84, "unsupported protocol version"),
    ClientIdentifierNotValid(0x85, "client identifier not valid"),
    BadUserNameOrPassword(0x86, "bad username or password"),
    NotAuthorized(0x87, "not authorized"),
    ServerUnavailable(0x88, "server unavailable"),
    ServerBusy(0x89, "server busy"),
    Banned(0x8A, "banned"),
    ServerShuttingDown(0x8B, "server shutting down"),
    BadAuthenticationMethod(0x8C, "bad authentication method"),
    KeepAliveTimeout(0x8D, "keep alive timeout"),
    SessionTakenOver(0x8E, "session takeover"),
    TopicFilterInvalid(0x8F, "topic filter invalid"),
    TopicNameInvalid(0x90, "topic name invalid"),
    PacketIdentifierInUse(0x91, "packet identifier in use"),
    PacketIdentifierNotFound(0x92, "packet identifier not found"),
    ReceiveMaximumExceeded(0x93, "receive maximum exceeded"),
    TopicAliasInvalid(0x94, "topic alias invalid"),
    PacketTooLarge(0x95, "packet too large"),
    MessageRateTooHigh(0x96, "message rate too high"),
    QuotaExceeded(0x97, "quota exceeded"),
    AdministrativeAction(0x98, "administrative action"),
    PayloadFormatInvalid(0x99, "payload format invalid"),
    RetainNotSupported(0x9A, "retain not supported"),
    QosNotSupported(0x9B, "qos not supported"),
    UseAnotherServer(0x9C, "use another server"),
    ServerMoved(0x9D, "server moved"),
    SharedSubscriptionsNotSupported(0x9E, "shared subscriptions not supported"),
    ConnectionRateExceeded(0x9F, "connection rate exceeded"),
    MaximumConnectTime(0xA0, "maximum connect time"),
    SubscriptionIdentifiersNotSupported(0xA1, "subscription identifiers not supported"),
    WildcardSubscriptionsNotSupported(0xA2, "wildcard subscriptions not supported");

    val isError: Boolean get() = code >= 0x80

    /** The 3.1.1 CONNACK return code (3.1.1 table 3.1) that stands for this reason; mochi-mqtt maps the same way. */
    val v3ConnAckCode: Int
        get() = when (this) {
            Success -> 0
            UnsupportedProtocolVersion -> 1
            ClientIdentifierNotValid -> 2
            ServerUnavailable, ServerBusy, ServerShuttingDown, UseAnotherServer, ServerMoved -> 3
            BadUserNameOrPassword -> 4
            NotAuthorized, Banned, BadAuthenticationMethod -> 5
            else -> 3
        }

    companion object {
        /** The reason that grants [qos] in a SUBACK. */
        fun granted(qos: Qos): ReasonCode = when (qos) {
            Qos.AtMostOnce -> Success
            Qos.AtLeastOnce -> GrantedQos1
            Qos.ExactlyOnce -> GrantedQos2
        }

        fun of(code: Int): ReasonCode? = entries.firstOrNull { it.code == code }
    }
}

/** A packet that cannot be decoded, or that breaks a rule of the protocol: the connection is closed (with [code] on MQTT 5). */
class PacketException(val code: ReasonCode, message: String) : Exception(message)

internal fun malformed(message: String): Nothing = throw PacketException(ReasonCode.MalformedPacket, message)

internal fun protocolError(message: String): Nothing = throw PacketException(ReasonCode.ProtocolError, message)
