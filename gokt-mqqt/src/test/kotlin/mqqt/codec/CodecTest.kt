@file:GoExternalTest // mqqt.testkit imports mqqt.codec

package mqqt.codec

import go.bufio.newReader
import go.bytes.newReader as bytesReader
import go.testing.T
import gokotlin.GoExternalTest
import gokotlin.testing.subtest
import mqqt.testkit.hex
import mqqt.testkit.toHex
import kotlin.test.*

private fun encode(p: Packet, version: ProtocolVersion): ByteArray {
    val b = ByteBuilder(64)
    b.writePacket(p, version)
    return b.toByteArray()
}

private fun decode(bytes: ByteArray, version: ProtocolVersion = ProtocolVersion.V311, max: Int = MAX_VARINT): Packet {
    val r = PacketReader(newReader(bytesReader(bytes)), max)
    r.version = version
    return r.read()
}

private fun props(): Properties = Properties().apply {
    reasonString = "because"
    user.add(UserProperty("k", "v"))
}

private fun samples(v: ProtocolVersion): List<Packet> {
    val v5 = v.isV5
    val p = if (v5) props() else null
    val pub = if (v5) Properties().apply {
        payloadFormat = 1
        messageExpiry = 60
        contentType = "text/plain"
        responseTopic = "r/t"
        correlationData = byteArrayOf(1, 2)
        subscriptionIdentifiers.add(7)
        topicAlias = 3
        user.add(UserProperty("a", "b"))
    } else null
    val connectProps = if (v5) Properties().apply {
        sessionExpiry = 3600
        receiveMaximum = 10
        maximumPacketSize = 1024
        topicAliasMaximum = 5
        requestProblemInformation = 1
        requestResponseInformation = 0
        authenticationMethod = "plain"
        authenticationData = byteArrayOf(9)
    } else null
    val willProps = if (v5) Properties().apply { willDelay = 5; payloadFormat = 0 } else null
    val connAckProps = if (v5) Properties().apply {
        assignedClientId = "auto-1"
        serverKeepAlive = 30
        receiveMaximum = 1024
        maximumQos = 1
        retainAvailable = 1
        topicAliasMaximum = 10
        wildcardSubscriptionAvailable = 1
        subscriptionIdentifierAvailable = 1
        sharedSubscriptionAvailable = 1
        maximumPacketSize = 65536
        responseInformation = "ri"
        serverReference = "other:1883"
        sessionExpiry = 10
    } else null
    return listOf(
        Connect(v, "client-1", true, 60, null, null, null, connectProps),
        Connect(v, "c2", false, 0, "user", "secret".encodeToByteArray(), Will("will/t", "gone".encodeToByteArray(), Qos.AtLeastOnce, true, willProps), connectProps),
        ConnAck(true, ReasonCode.Success, connAckProps),
        ConnAck(false, ReasonCode.NotAuthorized, connAckProps),
        Publish("a/b", "hello".encodeToByteArray(), Qos.AtMostOnce, false, false, null, pub),
        Publish("a/b", ByteArray(0), Qos.AtLeastOnce, true, true, PacketId(1), pub),
        Publish("x", ByteArray(300) { it.toByte() }, Qos.ExactlyOnce, false, false, PacketId(65535), pub),
        PubAck(PacketId(5)),
        PubAck(PacketId(5), if (v5) ReasonCode.NoMatchingSubscribers else ReasonCode.Success, p),
        PubRec(PacketId(6)),
        PubRel(PacketId(7)),
        PubComp(PacketId(8), if (v5) ReasonCode.PacketIdentifierNotFound else ReasonCode.Success),
        Subscribe(PacketId(9), listOf(SubscriptionRequest("a/+", Qos.AtLeastOnce), SubscriptionRequest("#", Qos.ExactlyOnce, v5, v5, if (v5) RetainHandling.DoNotSend else RetainHandling.SendOnSubscribe)), if (v5) Properties().apply { subscriptionIdentifiers.add(42) } else null),
        SubAck(PacketId(9), listOf(ReasonCode.GrantedQos1, ReasonCode.UnspecifiedError, ReasonCode.Success), p),
        Unsubscribe(PacketId(10), listOf("a/+", "#"), if (v5) Properties().apply { user.add(UserProperty("u", "1")) } else null),
        UnsubAck(PacketId(10), if (v5) listOf(ReasonCode.Success, ReasonCode.NoSubscriptionExisted) else emptyList(), p),
        PingReq,
        PingResp,
        Disconnect(),
        Disconnect(if (v5) ReasonCode.ServerShuttingDown else ReasonCode.Success, if (v5) Properties().apply { sessionExpiry = 0; reasonString = "bye" } else null),
    ) + if (v5) listOf(Auth(ReasonCode.ContinueAuthentication, Properties().apply { authenticationMethod = "scram" })) else emptyList()
}

@Test
fun everyPacketTypeRoundTrips(t: T) {
    for (v in ProtocolVersion.entries) {
        for ((i, p) in samples(v).withIndex()) {
            t.subtest("$v/$i-${p.type}") { _ ->
                val bytes = encode(p, v)
                val back = decode(bytes, v)
                assertEquals(p.type, back.type)
                assertEquals(bytes.toHex(), encode(back, v).toHex(), "re-encoding gives the same bytes")
            }
        }
    }
}

@Test
fun decodedFieldsMatch() {
    val pub = assertIs<Publish>(decode(encode(Publish("s/1", "p".encodeToByteArray(), Qos.ExactlyOnce, true, true, PacketId(300)), ProtocolVersion.V311)))
    assertEquals("s/1", pub.topic)
    assertEquals(Qos.ExactlyOnce, pub.qos)
    assertTrue(pub.retain)
    assertTrue(pub.dup)
    assertEquals(300, pub.packetId?.value)

    val c = assertIs<Connect>(decode(hex("10 1c 0004 4d515454 04 c6 003c 0002 6331 0001 77 0002 6869 0001 75 0002 7077")))
    assertEquals(ProtocolVersion.V311, c.version)
    assertEquals("c1", c.clientId)
    assertTrue(c.clean)
    assertEquals(60, c.keepAlive)
    assertEquals("u", c.username)
    assertEquals("pw", c.password?.decodeToString())
    val will = assertNotNull(c.will)
    assertEquals("w", will.topic)
    assertEquals("hi", will.payload.decodeToString())
    assertEquals(Qos.AtMostOnce, will.qos)
}

@Test
fun v5PropertiesRoundTrip() {
    val p = samples(ProtocolVersion.V5).first { it is Publish } as Publish
    val back = decode(encode(p, ProtocolVersion.V5), ProtocolVersion.V5) as Publish
    val props = assertNotNull(back.properties)
    assertEquals(1, props.payloadFormat)
    assertEquals(60L, props.messageExpiry)
    assertEquals("text/plain", props.contentType)
    assertEquals("r/t", props.responseTopic)
    assertContentEquals(byteArrayOf(1, 2), props.correlationData)
    assertEquals(listOf(7), props.subscriptionIdentifiers)
    assertEquals(3, props.topicAlias)
    assertEquals("a=b", props.user.joinToString { "${it.name}=${it.value}" })
}

class VarintCase(val value: Int, val bytes: String)

@Test
fun varintEdges(t: T) {
    val cases = listOf(
        VarintCase(0, "00"), VarintCase(127, "7f"), VarintCase(128, "8001"), VarintCase(16_383, "ff7f"),
        VarintCase(16_384, "808001"), VarintCase(2_097_151, "ffff7f"), VarintCase(2_097_152, "80808001"), VarintCase(MAX_VARINT, "ffffff7f"),
    )
    for (c in cases) {
        t.subtest("${c.value}") { _ ->
            val b = ByteBuilder(4)
            b.varint(c.value)
            assertEquals(c.bytes, b.toByteArray().toHex())
            assertEquals(c.bytes.length / 2, varintSize(c.value))
            val cur = ByteCursor()
            cur.reset(hex(c.bytes))
            assertEquals(c.value, cur.varint())
        }
    }
}

@Test
fun fiveByteVarintIsAnError() {
    val cur = ByteCursor()
    cur.reset(hex("ffffffff7f"))
    assertEquals(ReasonCode.MalformedPacket, assertFailsWith<PacketException> { cur.varint() }.code)
    // as the remaining length of a fixed header
    assertEquals(ReasonCode.MalformedPacket, assertFailsWith<PacketException> { decode(hex("30 ffffffff7f")) }.code)
}

class MalformedCase(val name: String, val bytes: String, val code: ReasonCode, val version: ProtocolVersion = ProtocolVersion.V311)

@Test
fun malformedPacketsAreTypedErrors(t: T) {
    val cases = listOf(
        MalformedCase("reserved type 0", "00 00", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-2.2.2-2] PUBREL without flag bit 1", "60 02 0001", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-2.2.2-2] SUBSCRIBE without flag bit 1", "80 06 0001 0001 61 00", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-3.3.1-4] PUBLISH QoS 3", "36 05 0001 61 0001", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-3.3.1-2] DUP on QoS 0", "38 03 0001 61", ReasonCode.MalformedPacket),
        MalformedCase("PUBLISH QoS 1 without packet id", "32 03 0001 61", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-2.3.1-1] packet id 0", "32 05 0001 61 0000", ReasonCode.ProtocolError),
        MalformedCase("[MQTT-3.8.3-3] SUBSCRIBE without filters", "82 02 0001", ReasonCode.ProtocolError),
        MalformedCase("subscription QoS 3", "82 06 0001 0001 61 03", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-3.8.3-4] reserved subscription bits on 3.1.1", "82 06 0001 0001 61 04", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-3.10.3-2] UNSUBSCRIBE without filters", "a2 02 0001", ReasonCode.ProtocolError),
        MalformedCase("[MQTT-3.1.2-3] CONNECT reserved flag", "10 0d 0004 4d515454 04 03 003c 0001 63", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-3.1.2-13] will QoS without will flag", "10 0d 0004 4d515454 04 0a 003c 0001 63", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-3.1.2-22] password without user name", "10 10 0004 4d515454 04 42 003c 0001 63 0001 70", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-3.1.2-2] protocol level 3", "10 0d 0004 4d515454 03 02 003c 0001 63", ReasonCode.UnsupportedProtocolVersion),
        MalformedCase("[MQTT-3.1.2-1] protocol name", "10 0d 0004 4d515458 04 02 003c 0001 63", ReasonCode.UnsupportedProtocolVersion),
        MalformedCase("[MQTT-1.5.3-1] invalid UTF-8", "10 0d 0004 4d515454 04 02 003c 0001 ff", ReasonCode.MalformedPacket),
        MalformedCase("[MQTT-1.5.3-2] U+0000 in a string", "30 04 0002 6100", ReasonCode.MalformedPacket),
        MalformedCase("string longer than the packet", "30 04 0009 6161", ReasonCode.MalformedPacket),
        MalformedCase("PINGREQ with a body", "c0 01 00", ReasonCode.MalformedPacket),
        MalformedCase("AUTH on 3.1.1", "f0 00", ReasonCode.MalformedPacket),
        MalformedCase("5.0 unknown property", "30 05 0001 61 01 7f", ReasonCode.MalformedPacket, ProtocolVersion.V5),
        MalformedCase("5.0 property not allowed in PUBLISH", "30 07 0001 61 03 2401 00", ReasonCode.ProtocolError, ProtocolVersion.V5),
        MalformedCase("[MQTT-2.2.2-2] 5.0 property twice", "30 08 0001 61 04 0101 0101", ReasonCode.ProtocolError, ProtocolVersion.V5),
        MalformedCase("5.0 reserved subscription bits", "82 07 0001 00 0001 61 c0", ReasonCode.MalformedPacket, ProtocolVersion.V5),
        MalformedCase("5.0 retain handling 3", "82 07 0001 00 0001 61 30", ReasonCode.ProtocolError, ProtocolVersion.V5),
    )
    for (c in cases) {
        t.subtest(c.name) { _ ->
            val e = assertFailsWith<PacketException> { decode(hex(c.bytes), c.version) }
            assertEquals(c.code, e.code, e.message)
        }
    }
}

@Test
fun packetTooLarge() {
    val e = assertFailsWith<PacketException> { decode(hex("30 0a 0001 61 6161616161616161"), max = 8) }
    assertEquals(ReasonCode.PacketTooLarge, e.code)
}

@Test
fun truncatedInputIsAnExceptionNotAPanic() {
    // the stream ends inside the body: io.ReadFull's unexpected EOF, thrown as a GoError
    val e = assertFails { decode(hex("30 0a 0001 61")) }
    assertTrue(e.message?.contains("EOF") == true, e.message)
}

@Test
fun v3SubAckWritesFailureAs0x80() {
    val bytes = encode(SubAck(PacketId(1), listOf(ReasonCode.NotAuthorized, ReasonCode.GrantedQos2)), ProtocolVersion.V311)
    assertEquals("9004000180" + "02", bytes.toHex())
}

@Test
fun v3ConnAckCodes() {
    assertEquals("20020001", encode(ConnAck(false, ReasonCode.UnsupportedProtocolVersion), ProtocolVersion.V311).toHex())
    assertEquals("20020005", encode(ConnAck(false, ReasonCode.NotAuthorized), ProtocolVersion.V311).toHex())
    assertEquals("20020104", encode(ConnAck(true, ReasonCode.BadUserNameOrPassword), ProtocolVersion.V311).toHex())
}
