package mqqt.broker

import go.time.now
import go.time.sleep
import gokotlin.concurrent.milliseconds
import mqqt.codec.Disconnect
import mqqt.codec.PacketId
import mqqt.codec.Properties
import mqqt.codec.PubRec
import mqqt.codec.PubRel
import mqqt.codec.Publish
import mqqt.codec.ReasonCode
import mqqt.codec.RetainHandling
import mqqt.codec.UserProperty
import kotlin.test.*

private fun props(block: Properties.() -> Unit): Properties = Properties().apply(block)

@Test
fun `MQTT-3_2_2 CONNACK properties - receive maximum, topic alias maximum, assigned id, capped session expiry, server keep alive`() =
    withBroker({ limits { serverKeepAlive = 30 } }) {
        v5("") {
            val ack = connect(properties = props { sessionExpiry = 0xFFFFFFFFL })!!
            val p = ack.properties!!
            assertEquals(1024, p.receiveMaximum)
            assertEquals(65535, p.topicAliasMaximum)
            assertEquals(20, p.assignedClientId?.length, "[MQTT-3.2.2-16]")
            assertEquals(2 * 24 * 3600L, p.sessionExpiry, "capped at store { sessionExpiry } (2 days)")
            assertEquals(30, p.serverKeepAlive, "[MQTT-3.2.2-21]")
            assertNull(p.maximumQos, "QoS 2 is supported: not sent")
            assertNull(p.retainAvailable)
        }
    }

@Test
fun `a refused 5_0 CONNECT carries the reason string, enhanced auth is refused with 0x8C`() = withBroker({ auth { user("alice", "secret") } }) {
    v5("c") {
        val ack = connect(username = "alice", password = "wrong", expect = ReasonCode.BadUserNameOrPassword)!!
        assertEquals("bad username or password", ack.properties?.reasonString)
        expectClosed()
    }
    v5("c") { connect(username = "alice", password = "secret", properties = props { authenticationMethod = "SCRAM-SHA-1" }, expect = ReasonCode.BadAuthenticationMethod) }
}

@Test
fun `MQTT-3_1_2-23 session expiry - kept for its interval, gone after it, 0 ends with the connection`() = withBroker {
    v5("s") { connect(properties = sessionExpiry(60)); subscribe("e", qos = 1); expectSubAck(1); disconnect() }.expectClosed()
    client("pub") { connect(); expectPubAck(publish("e", "kept", qos = 1)) }
    v5("s") { connect(clean = false, sessionPresent = true, properties = sessionExpiry(60)); receiveAndAck("e", "kept", qos = 1); disconnect() }.expectClosed()
    assertEquals(0, broker.expireSessions(now().unixMilli() + 30_000))
    assertEquals(1, broker.expireSessions(now().unixMilli() + 61_000))
    v5("s") { connect(clean = false, sessionPresent = false) } // expiry 0 (no property): ends with this connection
    v5("s") { connect(clean = false, sessionPresent = false) }
}

@Test
fun `MQTT-3_14_2-2 a DISCONNECT may not set a session expiry when the CONNECT had 0`() = withBroker {
    v5("s") {
        connect()
        send(Disconnect(ReasonCode.Success, sessionExpiry(60)))
        assertEquals(ReasonCode.ProtocolError, expectClosed()?.reason)
    }
    v5("t") {
        connect(properties = sessionExpiry(60))
        send(Disconnect(ReasonCode.Success, sessionExpiry(0))) // shortened to 0: the session ends now
        expectClosed()
    }
    v5("t") { connect(clean = false, sessionPresent = false, properties = sessionExpiry(60)) }
}

@Test
fun `MQTT-3_3_2-6 message expiry - the remaining interval is forwarded, an expired message is not delivered`() = withBroker {
    val live = v5("live") { connect(); subscribe("m"); expectSubAck(0) }
    v5("q") { connect(properties = sessionExpiry(60)); subscribe("m", qos = 1); expectSubAck(1); disconnect() }.expectClosed()
    v5("pub") {
        connect()
        publish("m", "lasts", properties = props { messageExpiry = 60 })
        expectPubAck(publish("m", "short", qos = 1, properties = props { messageExpiry = 1 }))
        expectPubAck(publish("r", "retained short", qos = 1, retain = true, properties = props { messageExpiry = 1 }))
    }
    val p = live.expectPublish("m", "lasts")
    val remaining = p.properties!!.messageExpiry!!
    assertTrue(remaining in 59L..60L, "remaining $remaining")
    live.expectPublish("m", "short")
    sleep(1100.milliseconds) // the expiry under test
    v5("q") { connect(clean = false, sessionPresent = true, properties = sessionExpiry(60)); expectNothing() } // [MQTT-3.3.2-5]
    v5("late") { connect(); subscribe("r"); expectSubAck(0); expectNothing() }
}

@Test
fun `MQTT-3_3_2-12 topic aliases from the client - set, used, invalid`() = withBroker {
    val sub = client("sub") { connect(); subscribe("long/topic/name"); expectSubAck(0) }
    v5("pub") {
        connect()
        publish("long/topic/name", "set", properties = props { topicAlias = 3 })
        publish("", "used", properties = props { topicAlias = 3 })
        expectNothing()
    }
    sub.expectPublish("long/topic/name", "set")
    sub.expectPublish("long/topic/name", "used")
    v5("zero") { connect(); publish("t", "x", properties = props { topicAlias = 0 }); assertEquals(ReasonCode.TopicAliasInvalid, expectClosed()?.reason) }
    v5("unknown") { connect(); publish("", "x", properties = props { topicAlias = 9 }); assertEquals(ReasonCode.ProtocolError, expectClosed()?.reason) }
}

@Test
fun `topic aliases to the client - assigned in order up to its maximum, as mochi-mqtt does`() = withBroker {
    val sub = v5("sub") { connect(properties = props { topicAliasMaximum = 2 }); subscribe("#"); expectSubAck(0) }
    client("pub") { connect(); for (t in listOf("a", "a", "b", "c", "b")) publish(t, t) ; expectNothing() }
    fun next(): Pair<String, Int?> = sub.expect<Publish>().let { it.topic to it.properties?.topicAlias }
    assertEquals("a" to 1, next())
    assertEquals("" to 1, next())
    assertEquals("b" to 2, next())
    assertEquals("c" to null, next(), "no alias left")
    assertEquals("" to 2, next())
}

@Test
fun `MQTT-3_3_2-17 user properties and the other publish properties reach the subscriber; SUBACK echoes the user properties`() = withBroker {
    val sub = v5("sub") {
        connect()
        subscribe("p", properties = props { user.add(UserProperty("trace", "1")); subscriptionIdentifiers.add(7) })
        assertEquals(listOf("trace" to "1"), expect<mqqt.codec.SubAck>().properties?.user?.map { it.name to it.value })
    }
    v5("pub") {
        connect()
        publish("p", "x", properties = props {
            user.add(UserProperty("k", "v")); user.add(UserProperty("k", "w"))
            contentType = "text/plain"; responseTopic = "reply/1"; correlationData = "id".encodeToByteArray(); payloadFormat = 1
        })
    }
    val p = sub.expectPublish("p", "x").properties!!
    assertEquals(listOf("k" to "v", "k" to "w"), p.user.map { it.name to it.value }, "[MQTT-3.3.2-18] in order")
    assertEquals("text/plain", p.contentType)
    assertEquals("reply/1", p.responseTopic)
    assertEquals("id", p.correlationData?.decodeToString())
    assertEquals(1, p.payloadFormat)
    assertEquals(listOf(7), p.subscriptionIdentifiers, "[MQTT-3.3.4-3]")
}

@Test
fun `MQTT-3_8_3 subscription options - no local, retain as published, retain handling`() = withBroker {
    v5("me") {
        connect()
        subscribe("own", noLocal = true); expectSubAck(0)
        publish("own", "not back to me")
        expectNothing() // [MQTT-3.8.3-3]
        subscribe("keep", retainAsPublished = true); expectSubAck(0)
        publish("keep", "flag kept", retain = true)
        expectPublish("keep", "flag kept", retain = true)
        subscribe("keep", retainHandling = RetainHandling.SendOnNewSubscribe); expectSubAck(0)
        expectNothing() // the subscription existed: no retained message
        subscribe("keep", retainHandling = RetainHandling.DoNotSend); expectSubAck(0)
        expectNothing()
        subscribe("keep"); expectSubAck(0)
        expectPublish("keep", "flag kept", retain = true)
    }
}

@Test
fun `server DISCONNECT reasons - session taken over (0x8E) with a reason string`() = withBroker {
    val first = v5("same") { connect() }
    v5("same") { connect() }
    val d = first.expectClosed()!!
    assertEquals(ReasonCode.SessionTakenOver, d.reason)
    assertEquals("session takeover", d.properties?.reasonString)
}

@Test
fun `will delay interval - sent after the delay, not when the client comes back first`() = withBroker {
    val watcher = client("w") { connect(); subscribe("will/#"); expectSubAck(0) }
    v5("late") { connect(properties = sessionExpiry(60), will = will("will/late", "gone", properties = props { willDelay = 1 })) }.drop()
    watcher.expectNothing()
    watcher.expectPublish("will/late", "gone") // within the 2 s receive timeout, after 1 s
    v5("back") { connect(properties = sessionExpiry(60), will = will("will/back", "gone", properties = props { willDelay = 1 })) }.drop()
    v5("back") { connect(clean = false, sessionPresent = true, properties = sessionExpiry(60)) } // [MQTT-3.1.3-9]
    sleep(1300.milliseconds) // the delay under test
    watcher.expectNothing()
}

@Test
fun `MQTT-3_3_4-9 the client's receive maximum bounds the messages in flight to it`() = withBroker {
    val sub = v5("sub") { connect(properties = props { receiveMaximum = 1 }); subscribe("r", qos = 1); expectSubAck(1) }
    client("pub") { connect(); expectPubAck(publish("r", "1", qos = 1)); expectPubAck(publish("r", "2", qos = 1)) }
    val first = sub.expectPublish("r", "1")
    sub.expectNothing()
    sub.ack(first)
    sub.receiveAndAck("r", "2")
}

@Test
fun `MQTT-3_1_2-25 a message above the client's maximum packet size is not sent`() = withBroker {
    val sub = v5("sub") { connect(properties = props { maximumPacketSize = 100 }); subscribe("big", qos = 1); expectSubAck(1) }
    client("pub") { connect(); expectPubAck(publish("big", "x".repeat(200), qos = 1)); expectPubAck(publish("big", "small", qos = 1)) }
    sub.receiveAndAck("big", "small")
    sub.expectNothing() // the PUBACK is processed before the PINGRESP
    assertEquals(0, broker.sessionOf("sub")!!.inflightCount, "the big one counts as delivered")
}

@Test
fun `MQTT-3_3_4-8 more QoS 2 messages than the receive maximum is 0x93`() = withBroker({ protocol { receiveMaximum = 2 } }) {
    v5("pub") {
        connect()
        for (i in 1..2) expectPubRec(publish("t", "m$i", qos = 2))
        publish("t", "m3", qos = 2)
        assertEquals(ReasonCode.ReceiveMaximumExceeded, expectClosed()?.reason)
    }
}

@Test
fun `MQTT-3_3_1-13 without retained messages CONNACK says so and a retained PUBLISH is 0x9A`() = withBroker({ retained { enabled = false } }) {
    v5("pub") {
        assertEquals(0, connect()!!.properties?.retainAvailable)
        publish("t", "x", retain = true)
        assertEquals(ReasonCode.RetainNotSupported, expectClosed()?.reason)
    }
}

@Test
fun `an ack for an unknown packet id carries the reason string`() = withBroker {
    v5("a") {
        connect()
        send(PubRel(PacketId(51)))
        assertEquals("packet identifier not found", expectPubComp(PacketId(51), ReasonCode.PacketIdentifierNotFound).properties?.reasonString)
        send(PubRec(PacketId(52)))
        assertEquals("packet identifier not found", expectPubRel(PacketId(52), ReasonCode.PacketIdentifierNotFound).properties?.reasonString)
    }
}
