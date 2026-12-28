package mqqt.codec

import go.bufio.Reader
import go.io.readFull

/**
 * Reads packets from a buffered connection. [version] is the protocol level of the connection (set after CONNECT, which
 * carries its own); [maxPacketSize] bounds the remaining length ([MQTT-3.2.2-15] on 5.0, a limit of the broker on 3.1.1).
 */
class PacketReader(private val r: Reader, var maxPacketSize: Int = MAX_VARINT) {
    var version: ProtocolVersion = ProtocolVersion.V311
    private val cursor = ByteCursor()

    /** The number of bytes of the last packet (fixed header included), for the byte counters. */
    var lastSize: Int = 0
        private set

    /** Reads one whole packet. A Go read error (EOF, deadline, reset) is thrown as the GoError of the read. */
    fun read(): Packet {
        val header = r.readByte().toInt()
        val type = PacketType.of(header shr 4) ?: malformed("reserved packet type 0")
        val length = readLength()
        lastSize = 1 + varintSize(length) + length
        if (lastSize > maxPacketSize) throw PacketException(ReasonCode.PacketTooLarge, "packet of $lastSize bytes, limit $maxPacketSize")
        val flags = header and 0x0f
        if (type != PacketType.Publish && flags != type.requiredFlags) malformed("flags $flags of $type") // [MQTT-2.2.2-2]
        val body = ByteArray(length)
        if (length > 0) readFull(r, body)
        cursor.reset(body)
        val packet = cursor.decode(type, flags, version)
        if (cursor.remaining != 0) malformed("${cursor.remaining} bytes after the $type packet")
        return packet
    }

    private fun readLength(): Int {
        var value = 0
        var shift = 0
        repeat(4) {
            val b = r.readByte().toInt()
            value = value or ((b and 0x7f) shl shift)
            if (b and 0x80 == 0) return value
            shift += 7
        }
        malformed("remaining length longer than 4 bytes") // [MQTT-1.5.5-1]
    }
}

/** Decodes the body of one packet; [version] decides whether property blocks and reason codes are present. */
fun ByteCursor.decode(type: PacketType, flags: Int, version: ProtocolVersion): Packet {
    val v5 = version.isV5
    return when (type) {
        PacketType.Connect -> decodeConnect()
        PacketType.ConnAck -> {
            val ackFlags = u8()
            if (ackFlags and 0xfe != 0) malformed("CONNACK flags $ackFlags")
            val code = u8()
            val reason = if (v5) ReasonCode.of(code) ?: malformed("CONNACK reason $code") else v3ConnAckReason(code)
            ConnAck(ackFlags == 1, reason, if (v5) readProperties(PropertyContext.ConnAck) else null)
        }
        PacketType.Publish -> {
            val qos = Qos.of((flags shr 1) and 3) ?: malformed("PUBLISH with QoS 3") // [MQTT-3.3.1-4]
            val dup = flags and 8 != 0
            if (dup && qos == Qos.AtMostOnce) malformed("DUP set on a QoS 0 PUBLISH") // [MQTT-3.3.1-2]
            val topic = utf8()
            val id = if (qos == Qos.AtMostOnce) null else packetId()
            val props = if (v5) readProperties(PropertyContext.Publish) else null
            Publish(topic, rest(), qos, flags and 1 != 0, dup, id, props)
        }
        PacketType.PubAck -> PubAck(packetId(), ackReason(v5), ackProperties(v5))
        PacketType.PubRec -> PubRec(packetId(), ackReason(v5), ackProperties(v5))
        PacketType.PubRel -> PubRel(packetId(), ackReason(v5), ackProperties(v5))
        PacketType.PubComp -> PubComp(packetId(), ackReason(v5), ackProperties(v5))
        PacketType.Subscribe -> {
            val id = packetId()
            val props = if (v5) readProperties(PropertyContext.Subscribe) else null
            val subscriptions = buildList {
                while (remaining > 0) {
                    val filter = utf8()
                    val options = u8()
                    if (options and (if (v5) 0xc0 else 0xfc) != 0) malformed("reserved subscription option bits $options") // [MQTT-3.8.3-4], [MQTT-3.8.3-5]
                    val qos = Qos.of(options and 3) ?: malformed("subscription with QoS 3")
                    val retainHandling = RetainHandling.of((options shr 4) and 3) ?: protocolError("retain handling 3")
                    add(SubscriptionRequest(filter, qos, options and 4 != 0, options and 8 != 0, retainHandling))
                }
            }
            if (subscriptions.isEmpty()) protocolError("SUBSCRIBE without a topic filter") // [MQTT-3.8.3-3]
            Subscribe(id, subscriptions, props)
        }
        PacketType.SubAck -> {
            val id = packetId()
            val props = if (v5) readProperties(PropertyContext.SubAck) else null
            SubAck(id, buildList { while (remaining > 0) add(ReasonCode.of(u8()) ?: malformed("SUBACK reason")) }, props)
        }
        PacketType.Unsubscribe -> {
            val id = packetId()
            val props = if (v5) readProperties(PropertyContext.Unsubscribe) else null
            val filters = buildList { while (remaining > 0) add(utf8()) }
            if (filters.isEmpty()) protocolError("UNSUBSCRIBE without a topic filter") // [MQTT-3.10.3-2]
            Unsubscribe(id, filters, props)
        }
        PacketType.UnsubAck -> {
            val id = packetId()
            if (!v5) UnsubAck(id)
            else {
                val props = readProperties(PropertyContext.UnsubAck)
                UnsubAck(id, buildList { while (remaining > 0) add(ReasonCode.of(u8()) ?: malformed("UNSUBACK reason")) }, props)
            }
        }
        PacketType.PingReq -> PingReq
        PacketType.PingResp -> PingResp
        PacketType.Disconnect -> {
            if (!v5 || remaining == 0) Disconnect()
            else {
                val reason = ReasonCode.of(u8()) ?: malformed("DISCONNECT reason")
                Disconnect(reason, if (remaining > 0) readProperties(PropertyContext.Disconnect) else null)
            }
        }
        PacketType.Auth -> {
            if (!v5) malformed("AUTH on MQTT 3.1.1")
            if (remaining == 0) Auth()
            else {
                val reason = ReasonCode.of(u8()) ?: malformed("AUTH reason")
                Auth(reason, if (remaining > 0) readProperties(PropertyContext.Auth) else null)
            }
        }
    }
}

private fun ByteCursor.packetId(): PacketId {
    val id = u16()
    if (id == 0) protocolError("packet identifier 0") // [MQTT-2.3.1-1]
    return PacketId(id)
}

private fun ByteCursor.ackReason(v5: Boolean): ReasonCode =
    if (v5 && remaining > 0) ReasonCode.of(u8()) ?: malformed("unknown reason code") else ReasonCode.Success

private fun ByteCursor.ackProperties(v5: Boolean): Properties? =
    if (v5 && remaining > 0) readProperties(PropertyContext.Ack) else null

private fun v3ConnAckReason(code: Int): ReasonCode = when (code) {
    0 -> ReasonCode.Success
    1 -> ReasonCode.UnsupportedProtocolVersion
    2 -> ReasonCode.ClientIdentifierNotValid
    3 -> ReasonCode.ServerUnavailable
    4 -> ReasonCode.BadUserNameOrPassword
    5 -> ReasonCode.NotAuthorized
    else -> malformed("CONNACK return code $code")
}

private fun ByteCursor.decodeConnect(): Connect {
    val name = utf8()
    val level = u8()
    // [MQTT-3.1.2-2]: an unknown level is answered with CONNACK 0x01 (3.1.1) / 0x84 (5.0), the caller sends it.
    val version = ProtocolVersion.of(level) ?: throw PacketException(ReasonCode.UnsupportedProtocolVersion, "protocol level $level")
    if (name != "MQTT") throw PacketException(ReasonCode.UnsupportedProtocolVersion, "protocol name $name") // [MQTT-3.1.2-1]
    val flags = u8()
    if (flags and 1 != 0) malformed("reserved CONNECT flag") // [MQTT-3.1.2-3]
    val hasWill = flags and 4 != 0
    val willQos = Qos.of((flags shr 3) and 3) ?: malformed("will QoS 3") // [MQTT-3.1.2-14]
    val willRetain = flags and 0x20 != 0
    if (!hasWill && (willQos != Qos.AtMostOnce || willRetain)) malformed("will QoS or retain without a will") // [MQTT-3.1.2-13], [MQTT-3.1.2-15]
    val hasPassword = flags and 0x40 != 0
    val hasUsername = flags and 0x80 != 0
    if (!version.isV5 && hasPassword && !hasUsername) malformed("password without user name") // [MQTT-3.1.2-22]
    val keepAlive = u16()
    val props = if (version.isV5) readProperties(PropertyContext.Connect) else null
    val clientId = utf8()
    val will = if (!hasWill) null else {
        val willProps = if (version.isV5) readProperties(PropertyContext.Will) else null
        Will(utf8(), binary(), willQos, willRetain, willProps)
    }
    val username = if (hasUsername) utf8() else null
    val password = if (hasPassword) binary() else null
    return Connect(version, clientId, flags and 2 != 0, keepAlive, username, password, will, props)
}

/** Appends [p] as a whole packet (fixed header, remaining length, body) for a connection of [version]. */
fun ByteBuilder.writePacket(p: Packet, version: ProtocolVersion) {
    val v5 = version.isV5
    when (p) {
        is Connect -> {
            val propsSize = if (p.version.isV5) p.properties.withLength() else 0
            val will = p.will
            var size = 6 + 1 + 1 + 2 + propsSize + 2 + p.clientId.length
            if (will != null) size += (if (p.version.isV5) will.properties.withLength() else 0) + 2 + will.topic.length + 2 + will.payload.size
            p.username?.let { size += 2 + it.length }
            p.password?.let { size += 2 + it.size }
            header(0x10, size)
            utf8("MQTT")
            u8(p.version.level)
            var flags = if (p.clean) 2 else 0
            if (will != null) flags = flags or 4 or (will.qos.code shl 3) or (if (will.retain) 0x20 else 0)
            if (p.password != null) flags = flags or 0x40
            if (p.username != null) flags = flags or 0x80
            u8(flags)
            u16(p.keepAlive)
            if (p.version.isV5) writeProperties(p.properties)
            utf8(p.clientId)
            if (will != null) {
                if (p.version.isV5) writeProperties(will.properties)
                utf8(will.topic)
                binary(will.payload)
            }
            p.username?.let { utf8(it) }
            p.password?.let { binary(it) }
        }
        is ConnAck -> {
            header(0x20, 2 + if (v5) p.properties.withLength() else 0)
            u8(if (p.sessionPresent) 1 else 0)
            u8(if (v5) p.reason.code else p.reason.v3ConnAckCode)
            if (v5) writeProperties(p.properties)
        }
        is Publish -> writePublish(p.topic, p.payload, p.qos, p.retain, p.dup, p.packetId, p.properties, v5)
        is Ack -> {
            val first = when (p) {
                is PubAck -> 0x40
                is PubRec -> 0x50
                is PubRel -> 0x62
                is PubComp -> 0x70
            }
            // 5.0: the reason may be left out when it is Success and there are no properties (3.4.2.1)
            val withReason = v5 && (p.reason != ReasonCode.Success || p.properties != null)
            val withProps = v5 && p.properties != null
            header(first, 2 + (if (withReason) 1 else 0) + (if (withProps) p.properties.withLength() else 0))
            u16(p.packetId.value)
            if (withReason) u8(p.reason.code)
            if (withProps) writeProperties(p.properties)
        }
        is Subscribe -> {
            var size = 2 + (if (v5) p.properties.withLength() else 0)
            for (s in p.subscriptions) size += 3 + s.filter.length
            header(0x82, size)
            u16(p.packetId.value)
            if (v5) writeProperties(p.properties)
            for (s in p.subscriptions) {
                utf8(s.filter)
                var options = s.qos.code
                if (v5) {
                    if (s.noLocal) options = options or 4
                    if (s.retainAsPublished) options = options or 8
                    options = options or (s.retainHandling.code shl 4)
                }
                u8(options)
            }
        }
        is SubAck -> {
            header(0x90, 2 + (if (v5) p.properties.withLength() else 0) + p.reasons.size)
            u16(p.packetId.value)
            if (v5) writeProperties(p.properties)
            // 3.1.1 knows 0x00..0x02 and 0x80 only ([MQTT-3.9.3-2])
            for (r in p.reasons) u8(if (v5 || !r.isError) r.code else 0x80)
        }
        is Unsubscribe -> {
            var size = 2 + (if (v5) p.properties.withLength() else 0)
            for (f in p.filters) size += 2 + f.length
            header(0xa2, size)
            u16(p.packetId.value)
            if (v5) writeProperties(p.properties)
            for (f in p.filters) utf8(f)
        }
        is UnsubAck -> {
            header(0xb0, 2 + if (v5) p.properties.withLength() + p.reasons.size else 0)
            u16(p.packetId.value)
            if (v5) {
                writeProperties(p.properties)
                for (r in p.reasons) u8(r.code)
            }
        }
        PingReq -> header(0xc0, 0)
        PingResp -> header(0xd0, 0)
        is Disconnect -> {
            if (!v5 || (p.reason == ReasonCode.Success && p.properties == null)) header(0xe0, 0)
            else {
                header(0xe0, 1 + p.properties.withLength())
                u8(p.reason.code)
                writeProperties(p.properties)
            }
        }
        is Auth -> {
            header(0xf0, 1 + p.properties.withLength())
            u8(p.reason.code)
            writeProperties(p.properties)
        }
    }
}

/** A PUBLISH without a [Publish] object: the writer of a connection sends a stored message this way, with the subscriber's QoS and id. */
fun ByteBuilder.writePublish(
    topic: String,
    payload: ByteArray,
    qos: Qos,
    retain: Boolean,
    dup: Boolean,
    packetId: PacketId?,
    properties: Properties?,
    v5: Boolean,
) {
    val size = 2 + topic.length + (if (packetId != null) 2 else 0) + (if (v5) properties.withLength() else 0) + payload.size
    header(0x30 or (if (dup) 8 else 0) or (qos.code shl 1) or (if (retain) 1 else 0), size)
    utf8(topic)
    if (packetId != null) u16(packetId.value)
    if (v5) writeProperties(properties)
    append(payload)
}

/** The size of [this] on the wire, fixed header included: what a client's Maximum Packet Size counts ([MQTT-3.1.2-24]). */
fun Publish.wireSize(v5: Boolean): Int {
    val remaining = 2 + topic.length + (if (packetId != null) 2 else 0) + (if (v5) properties.withLength() else 0) + payload.size
    return 1 + varintSize(remaining) + remaining
}

/** The size of a property block with its length prefix. */
private fun Properties?.withLength(): Int {
    val n = encodedSize()
    return varintSize(n) + n
}

private fun ByteBuilder.header(first: Int, remaining: Int) {
    u8(first)
    varint(remaining)
}
