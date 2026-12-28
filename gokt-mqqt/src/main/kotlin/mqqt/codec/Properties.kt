package mqqt.codec

/** A user property of MQTT 5 (0x26): a name/value pair; the order and duplicates are kept ([MQTT-3.3.2-18]). */
class UserProperty(val name: String, val value: String)

/** The property identifiers of MQTT 5 (section 2.2.2.2), with the packets each one may appear in. */
enum class PropertyId(val code: Int, private val packets: Int) {
    PayloadFormat(0x01, PUBLISH or WILL),
    MessageExpiry(0x02, PUBLISH or WILL),
    ContentType(0x03, PUBLISH or WILL),
    ResponseTopic(0x08, PUBLISH or WILL),
    CorrelationData(0x09, PUBLISH or WILL),
    SubscriptionIdentifier(0x0B, PUBLISH or SUBSCRIBE),
    SessionExpiry(0x11, CONNECT or CONNACK or DISCONNECT),
    AssignedClientId(0x12, CONNACK),
    ServerKeepAlive(0x13, CONNACK),
    AuthenticationMethod(0x15, CONNECT or CONNACK or AUTH),
    AuthenticationData(0x16, CONNECT or CONNACK or AUTH),
    RequestProblemInformation(0x17, CONNECT),
    WillDelay(0x18, WILL),
    RequestResponseInformation(0x19, CONNECT),
    ResponseInformation(0x1A, CONNACK),
    ServerReference(0x1C, CONNACK or DISCONNECT),
    ReasonString(0x1F, CONNACK or ACKS or SUBACK or UNSUBACK or DISCONNECT or AUTH),
    ReceiveMaximum(0x21, CONNECT or CONNACK),
    TopicAliasMaximum(0x22, CONNECT or CONNACK),
    TopicAlias(0x23, PUBLISH),
    MaximumQos(0x24, CONNACK),
    RetainAvailable(0x25, CONNACK),
    User(0x26, ALL),
    MaximumPacketSize(0x27, CONNECT or CONNACK),
    WildcardSubscriptionAvailable(0x28, CONNACK),
    SubscriptionIdentifierAvailable(0x29, CONNACK),
    SharedSubscriptionAvailable(0x2A, CONNACK);

    /** Whether the property may appear in [context] (one of the bit constants below, [PropertyContext]). */
    fun allowedIn(context: PropertyContext): Boolean = packets and context.bit != 0

    companion object {
        fun of(code: Int): PropertyId? = entries.firstOrNull { it.code == code }
    }
}

// The packets of [PropertyId], one bit each.
private const val CONNECT = 1
private const val CONNACK = 2
private const val PUBLISH = 4
private const val WILL = 8
private const val ACKS = 16
private const val SUBSCRIBE = 32
private const val SUBACK = 64
private const val UNSUBSCRIBE = 128
private const val UNSUBACK = 256
private const val DISCONNECT = 512
private const val AUTH = 1024
private const val ALL = 2047

/** Where a property block stands: the packet type, or the will properties of a CONNECT. */
enum class PropertyContext(val bit: Int) {
    Connect(CONNECT), ConnAck(CONNACK), Publish(PUBLISH), Will(WILL), Ack(ACKS), Subscribe(SUBSCRIBE), SubAck(SUBACK),
    Unsubscribe(UNSUBSCRIBE), UnsubAck(UNSUBACK), Disconnect(DISCONNECT), Auth(AUTH),
}

/**
 * The properties of an MQTT 5 packet. Every property is optional: `null` (or an empty list) means absent, so that the
 * encoder writes exactly what was set, in ascending identifier order (what mochi-mqtt writes as well, for the parity run).
 */
class Properties {
    var payloadFormat: Int? = null
    var messageExpiry: Long? = null
    var contentType: String? = null
    var responseTopic: String? = null
    var correlationData: ByteArray? = null
    val subscriptionIdentifiers: MutableList<Int> = mutableListOf()
    var sessionExpiry: Long? = null
    var assignedClientId: String? = null
    var serverKeepAlive: Int? = null
    var authenticationMethod: String? = null
    var authenticationData: ByteArray? = null
    var requestProblemInformation: Int? = null
    var willDelay: Long? = null
    var requestResponseInformation: Int? = null
    var responseInformation: String? = null
    var serverReference: String? = null
    var reasonString: String? = null
    var receiveMaximum: Int? = null
    var topicAliasMaximum: Int? = null
    var topicAlias: Int? = null
    var maximumQos: Int? = null
    var retainAvailable: Int? = null
    val user: MutableList<UserProperty> = mutableListOf()
    var maximumPacketSize: Long? = null
    var wildcardSubscriptionAvailable: Int? = null
    var subscriptionIdentifierAvailable: Int? = null
    var sharedSubscriptionAvailable: Int? = null

    /** A copy for an outgoing PUBLISH: the properties that are forwarded to subscribers ([MQTT-3.3.2-4], -17, -18). */
    fun forwarded(): Properties = Properties().also {
        it.payloadFormat = payloadFormat
        it.contentType = contentType
        it.responseTopic = responseTopic
        it.correlationData = correlationData
        it.user.addAll(user)
    }
}

/** [Properties.forwarded], or `null` when there is nothing to forward (no allocation for the common PUBLISH without properties). */
fun Properties.forwardedOrNull(): Properties? =
    if (payloadFormat == null && contentType == null && responseTopic == null && correlationData == null && user.isEmpty()) null else forwarded()

/** The properties of an outgoing PUBLISH with the writer's topic [alias] added: a copy, the message's own are shared. */
fun Properties?.withTopicAlias(alias: Int): Properties {
    val p = this?.forwarded() ?: Properties()
    if (this != null) {
        p.messageExpiry = messageExpiry
        p.subscriptionIdentifiers.addAll(subscriptionIdentifiers)
    }
    p.topicAlias = alias
    return p
}

/** Reads a property block at the cursor (the length varint first). Duplicate single-valued properties are a protocol error ([MQTT-2.2.2-2]). */
fun ByteCursor.readProperties(context: PropertyContext): Properties {
    val length = varint()
    if (length > remaining) malformed("property length $length beyond the packet")
    val end = pos + length
    val p = Properties()
    var seen = 0L
    while (pos < end) {
        val code = varint()
        val id = PropertyId.of(code) ?: malformed("unknown property 0x${code.toString(16)}")
        if (!id.allowedIn(context)) protocolError("property $id not allowed in $context")
        val bit = 1L shl code
        if (seen and bit != 0L && id != PropertyId.User && id != PropertyId.SubscriptionIdentifier) protocolError("property $id twice")
        seen = seen or bit
        when (id) {
            PropertyId.PayloadFormat -> p.payloadFormat = u8().also { if (it > 1) protocolError("payload format $it") }
            PropertyId.MessageExpiry -> p.messageExpiry = u32()
            PropertyId.ContentType -> p.contentType = utf8()
            PropertyId.ResponseTopic -> p.responseTopic = utf8()
            PropertyId.CorrelationData -> p.correlationData = binary()
            PropertyId.SubscriptionIdentifier -> p.subscriptionIdentifiers.add(varint().also { if (it == 0) protocolError("subscription identifier 0") })
            PropertyId.SessionExpiry -> p.sessionExpiry = u32()
            PropertyId.AssignedClientId -> p.assignedClientId = utf8()
            PropertyId.ServerKeepAlive -> p.serverKeepAlive = u16()
            PropertyId.AuthenticationMethod -> p.authenticationMethod = utf8()
            PropertyId.AuthenticationData -> p.authenticationData = binary()
            PropertyId.RequestProblemInformation -> p.requestProblemInformation = u8().also { if (it > 1) protocolError("request problem information $it") }
            PropertyId.WillDelay -> p.willDelay = u32()
            PropertyId.RequestResponseInformation -> p.requestResponseInformation = u8().also { if (it > 1) protocolError("request response information $it") }
            PropertyId.ResponseInformation -> p.responseInformation = utf8()
            PropertyId.ServerReference -> p.serverReference = utf8()
            PropertyId.ReasonString -> p.reasonString = utf8()
            PropertyId.ReceiveMaximum -> p.receiveMaximum = u16().also { if (it == 0) protocolError("receive maximum 0") }
            PropertyId.TopicAliasMaximum -> p.topicAliasMaximum = u16()
            PropertyId.TopicAlias -> p.topicAlias = u16()
            PropertyId.MaximumQos -> p.maximumQos = u8()
            PropertyId.RetainAvailable -> p.retainAvailable = u8()
            PropertyId.User -> p.user.add(UserProperty(utf8(), utf8()))
            PropertyId.MaximumPacketSize -> p.maximumPacketSize = u32().also { if (it == 0L) protocolError("maximum packet size 0") }
            PropertyId.WildcardSubscriptionAvailable -> p.wildcardSubscriptionAvailable = u8()
            PropertyId.SubscriptionIdentifierAvailable -> p.subscriptionIdentifierAvailable = u8()
            PropertyId.SharedSubscriptionAvailable -> p.sharedSubscriptionAvailable = u8()
        }
    }
    if (pos != end) malformed("property block overruns its length")
    return p
}

/** The encoded size of the property block without its length prefix; `null` properties are an empty block. */
fun Properties?.encodedSize(): Int {
    if (this == null) return 0
    var n = 0
    payloadFormat?.let { n += 2 }
    messageExpiry?.let { n += 5 }
    contentType?.let { n += 3 + it.length }
    responseTopic?.let { n += 3 + it.length }
    correlationData?.let { n += 3 + it.size }
    for (id in subscriptionIdentifiers) n += 1 + varintSize(id)
    sessionExpiry?.let { n += 5 }
    assignedClientId?.let { n += 3 + it.length }
    serverKeepAlive?.let { n += 3 }
    authenticationMethod?.let { n += 3 + it.length }
    authenticationData?.let { n += 3 + it.size }
    requestProblemInformation?.let { n += 2 }
    willDelay?.let { n += 5 }
    requestResponseInformation?.let { n += 2 }
    responseInformation?.let { n += 3 + it.length }
    serverReference?.let { n += 3 + it.length }
    reasonString?.let { n += 3 + it.length }
    receiveMaximum?.let { n += 3 }
    topicAliasMaximum?.let { n += 3 }
    topicAlias?.let { n += 3 }
    maximumQos?.let { n += 2 }
    retainAvailable?.let { n += 2 }
    for (u in user) n += 5 + u.name.length + u.value.length
    maximumPacketSize?.let { n += 5 }
    wildcardSubscriptionAvailable?.let { n += 2 }
    subscriptionIdentifierAvailable?.let { n += 2 }
    sharedSubscriptionAvailable?.let { n += 2 }
    return n
}

/** Writes the property block with its length prefix, in ascending identifier order. */
fun ByteBuilder.writeProperties(p: Properties?) {
    varint(p.encodedSize())
    if (p == null) return
    p.payloadFormat?.let { u8(0x01); u8(it) }
    p.messageExpiry?.let { u8(0x02); u32(it) }
    p.contentType?.let { u8(0x03); utf8(it) }
    p.responseTopic?.let { u8(0x08); utf8(it) }
    p.correlationData?.let { u8(0x09); binary(it) }
    for (id in p.subscriptionIdentifiers) { u8(0x0B); varint(id) }
    p.sessionExpiry?.let { u8(0x11); u32(it) }
    p.assignedClientId?.let { u8(0x12); utf8(it) }
    p.serverKeepAlive?.let { u8(0x13); u16(it) }
    p.authenticationMethod?.let { u8(0x15); utf8(it) }
    p.authenticationData?.let { u8(0x16); binary(it) }
    p.requestProblemInformation?.let { u8(0x17); u8(it) }
    p.willDelay?.let { u8(0x18); u32(it) }
    p.requestResponseInformation?.let { u8(0x19); u8(it) }
    p.responseInformation?.let { u8(0x1A); utf8(it) }
    p.serverReference?.let { u8(0x1C); utf8(it) }
    p.reasonString?.let { u8(0x1F); utf8(it) }
    p.receiveMaximum?.let { u8(0x21); u16(it) }
    p.topicAliasMaximum?.let { u8(0x22); u16(it) }
    p.topicAlias?.let { u8(0x23); u16(it) }
    p.maximumQos?.let { u8(0x24); u8(it) }
    p.retainAvailable?.let { u8(0x25); u8(it) }
    for (u in p.user) { u8(0x26); utf8(u.name); utf8(u.value) }
    p.maximumPacketSize?.let { u8(0x27); u32(it) }
    p.wildcardSubscriptionAvailable?.let { u8(0x28); u8(it) }
    p.subscriptionIdentifierAvailable?.let { u8(0x29); u8(it) }
    p.sharedSubscriptionAvailable?.let { u8(0x2A); u8(it) }
}
