package mqqt.broker

import mqqt.codec.ConnAck
import mqqt.codec.ReasonCode
import mqqt.testkit.hex
import gokotlin.concurrent.milliseconds
import go.time.sleep
import kotlin.test.*

// The protocol tests of the broker core over TCP, one normative statement (or a few close ones) per test; the clause
// ids of MQTT 3.1.1 are in the names. Nothing sleeps for synchronisation: every step is a protocol round trip.

@Test
fun `MQTT-3_2_2-1 CONNACK accepts a clean session without session present`() = withBroker {
    client("c1") { connect(clean = true, sessionPresent = false) }
}

@Test
fun `MQTT-3_1_0-1 a first packet that is not CONNECT closes the connection`() = withBroker {
    client("c1") {
        sendRaw(hex("c0 00"))
        expectClosed()
    }
}

@Test
fun `MQTT-3_1_0-2 a second CONNECT closes the connection`() = withBroker {
    client("c1") {
        connect()
        connect(expect = null)
        expectClosed()
    }
}

@Test
fun `MQTT-3_1_2-2 an unknown protocol level gets CONNACK 1 and the close`() = withBroker {
    client("c1") {
        sendRaw(hex("10 0d 0004 4d515454 03 02 003c 0001 63"))
        assertEquals(ReasonCode.UnsupportedProtocolVersion, expect<ConnAck>().reason)
        expectClosed()
    }
}

@Test
fun `MQTT-3_1_3-8 an empty client id with clean session 0 is rejected with 2`() = withBroker {
    client("") {
        connect(clean = false, expect = ReasonCode.ClientIdentifierNotValid)
        expectClosed()
    }
}

@Test
fun `MQTT-3_1_3-6 an empty client id with clean session 1 gets an id`() = withBroker {
    client("") { connect(clean = true) }
    assertEquals(1, broker.onlineCount)
}

@Test
fun `MQTT-3_3_1-4 a malformed packet closes the connection`() = withBroker {
    client("c1") {
        connect()
        sendRaw(hex("36 05 0001 61 0001")) // QoS 3
        expectClosed()
    }
}

@Test
fun `MQTT-3_3_2-2 a topic name with a wildcard closes the connection`() = withBroker {
    client("c1") {
        connect()
        publish("a/+", "x")
        expectClosed()
    }
}

@Test
fun `MQTT-3_12_4-1 PINGREQ is answered with PINGRESP`() = withBroker {
    client("c1") {
        connect()
        ping()
    }
}

@Test
fun `QoS 0 1 2 flows end to end at the subscription's QoS (MQTT-3_8_4-6)`() = withBroker {
    val sub = client("sub") {
        connect()
        subscribeAll("q/0" to 0, "q/1" to 1, "q/2" to 2)
        expectSubAck(0, 1, 2)
    }
    client("pub") {
        connect()
        publish("q/0", "zero", qos = 2).let { expectPubRec(it); pubrel(it!!); expectPubComp(it) } // downgraded to 0 for sub
        publish("q/1", "one", qos = 1).let { expectPubAck(it) }
        publish("q/2", "two", qos = 2).let { expectPubRec(it); pubrel(it!!); expectPubComp(it) }
    }
    sub.apply {
        expectPublish("q/0", "zero", qos = 0)
        receiveAndAck("q/1", "one", qos = 1)
        receiveAndAck("q/2", "two", qos = 2)
        expectNothing()
    }
}

@Test
fun `MQTT-4_3_3 a resent QoS 2 PUBLISH before PUBREL is delivered once`() = withBroker {
    val sub = client("sub") {
        connect()
        subscribe("x", qos = 2)
        expectSubAck(2)
    }
    client("pub") {
        connect()
        val id = publish("x", "once", qos = 2)
        expectPubRec(id)
        publish("x", "once", qos = 2, dup = true, id = id) // the same id again, DUP set
        expectPubRec(id)
        pubrel(id!!)
        expectPubComp(id)
    }
    sub.apply {
        receiveAndAck("x", "once", qos = 2)
        expectNothing()
    }
}

@Test
fun `MQTT-3_3_1-9 live delivery clears retain, MQTT-3_3_1-6 retained copies keep it, MQTT-3_3_1-10 empty payload clears`() = withBroker {
    client("pub") {
        connect()
        publish("r/a", "kept", qos = 1, retain = true).let { expectPubAck(it) }
    }
    val sub = client("sub") {
        connect()
        subscribe("r/#", qos = 1)
        expectSubAck(1)
        receiveAndAck("r/a", "kept", qos = 1).let { assertTrue(it.retain, "retained copy") }
    }
    client("pub2") {
        connect()
        publish("r/a", "live", retain = true)
        ping()
    }
    sub.expectPublish("r/a", "live", retain = false)
    client("pub3") {
        connect()
        publish("r/a", "", retain = true) // clears
        ping()
    }
    sub.expectPublish("r/a", "", retain = false)
    client("late") {
        connect()
        subscribe("r/#")
        expectSubAck(0)
        expectNothing()
    }
    assertEquals(0, broker.retained.size)
}

@Test
fun `wildcards and the dollar rule (MQTT-4_7_2-1)`() = withBroker {
    val sub = client("sub") {
        connect()
        subscribeAll("+/b" to 0, "a/#" to 0)
        expectSubAck(0, 0)
    }
    client("pub") {
        connect()
        publish("a/b", "both") // matches both filters: delivered once
        publish("x/b", "plus")
        publish("a/b/c", "hash")
        publish("\$X/b", "dollar") // no wildcard at the first level matches a $ topic
        ping()
    }
    sub.apply {
        expectPublish("a/b", "both")
        expectPublish("x/b", "plus")
        expectPublish("a/b/c", "hash")
        expectNothing()
    }
}

@Test
fun `MQTT-3_10_4-1 unsubscribe stops delivery and MQTT-3_8_4-3 subscribe replaces`() = withBroker {
    val sub = client("sub") {
        connect()
        subscribe("t", qos = 0)
        expectSubAck(0)
        subscribe("t", qos = 1) // replaces: QoS 1 now
        expectSubAck(1)
    }
    val pub = client("pub") {
        connect()
        publish("t", "one", qos = 1).let { expectPubAck(it) }
    }
    sub.receiveAndAck("t", "one", qos = 1)
    sub.unsubscribe("t")
    sub.expectUnsubAck()
    pub.apply {
        publish("t", "gone")
        ping()
    }
    sub.expectNothing()
}

@Test
fun `shared subscriptions deliver each message to one member, round robin`() = withBroker {
    val w1 = client("w1") { connect(); subscribe("\$share/g/jobs/+", qos = 1); expectSubAck(1) }
    val w2 = client("w2") { connect(); subscribe("\$share/g/jobs/+", qos = 1); expectSubAck(1) }
    client("pub") {
        connect()
        for (i in 1..4) publish("jobs/$i", "job $i", qos = 1).let { expectPubAck(it) }
    }
    // the trie hands out members in turn: w1 subscribed first
    w1.receiveAndAck("jobs/2", "job 2", qos = 1)
    w1.receiveAndAck("jobs/4", "job 4", qos = 1)
    w2.receiveAndAck("jobs/1", "job 1", qos = 1)
    w2.receiveAndAck("jobs/3", "job 3", qos = 1)
    w1.expectNothing()
    w2.expectNothing()
}

@Test
fun `MQTT-3_1_2-8 the will is published on an abrupt close`() = withBroker {
    val watcher = client("w") { connect(); subscribe("will/#", qos = 1); expectSubAck(1) }
    client("dying") {
        connect(will = will("will/dying", "gone", qos = 1))
        drop()
    }
    watcher.receiveAndAck("will/dying", "gone", qos = 1)
}

@Test
fun `MQTT-3_1_2-10 no will after DISCONNECT`() = withBroker {
    val watcher = client("w") { connect(); subscribe("will/#"); expectSubAck(0) }
    client("polite") {
        connect(will = will("will/polite", "gone"))
        disconnect()
        expectClosed()
    }
    watcher.expectNothing()
}

@Test
fun `MQTT-3_1_2-24 keep-alive expiry closes the connection and sends the will`() = withBroker {
    val watcher = client("w") { connect(); subscribe("will/#"); expectSubAck(0) }
    client("quiet") {
        connect(keepAlive = 1, will = will("will/quiet", "timeout"))
        // 1.5 s of silence is the protocol under test; the broker closes after it
        sleep(1800.milliseconds)
        expectClosed()
    }
    watcher.expectPublish("will/quiet", "timeout")
}

@Test
fun `MQTT-3_1_4-3 a second connection with the same id takes the session over`() = withBroker {
    val first = client("same") { connect(clean = false) }
    val watcher = client("w") { connect(); subscribe("will/#"); expectSubAck(0) }
    client("same") { connect(clean = false, sessionPresent = true) }
    first.expectClosed()
    assertEquals(2, broker.onlineCount)
    watcher.ping()
}

@Test
fun `MQTT-3_2_2-2 a persistent session keeps subscriptions and queued QoS 1 messages`() = withBroker {
    client("p") {
        connect(clean = false)
        subscribe("news", qos = 1)
        expectSubAck(1)
        disconnect()
        expectClosed()
    }
    client("pub") {
        connect()
        publish("news", "while you were away", qos = 1).let { expectPubAck(it) }
        publish("news", "zero is dropped offline", qos = 0)
        ping()
    }
    client("p") {
        connect(clean = false, sessionPresent = true)
        receiveAndAck("news", "while you were away", qos = 1)
        expectNothing()
    }
}

@Test
fun `MQTT-4_4_0-1 unacknowledged QoS 1 messages are resent with DUP on reconnect`() = withBroker {
    client("p") {
        connect(clean = false)
        subscribe("t", qos = 1)
        expectSubAck(1)
    }.let { p ->
        client("pub") { connect(); publish("t", "m", qos = 1).let { expectPubAck(it) } }
        p.expectPublish("t", "m", qos = 1, dup = false) // received, not acked
        p.drop()
    }
    client("p") {
        connect(clean = false, sessionPresent = true)
        receiveAndAck("t", "m", qos = 1).let { assertTrue(it.dup, "resent with DUP") }
        expectNothing()
    }
}

@Test
fun `MQTT-3_1_2-6 a clean session discards the previous session`() = withBroker {
    client("c") {
        connect(clean = false)
        subscribe("t")
        expectSubAck(0)
        disconnect()
        expectClosed()
    }
    client("c") { connect(clean = true, sessionPresent = false) }
    client("pub") { connect(); publish("t", "nobody"); ping() }
    assertEquals(0L, broker.subscriptions.size)
}
