package mqqt.broker

import go.net.dial
import go.runtime.gosched
import gokotlin.concurrent.milliseconds
import mqqt.codec.Publish
import mqqt.codec.Qos
import mqqt.codec.ReasonCode
import mqqt.config.KiB
import mqqt.config.MiB
import mqqt.config.OnFullQueue
import mqqt.testkit.TestClient
import kotlin.test.*

@Test
fun `inflight window holds QoS 1 messages until acks free a slot`() = withBroker({ limits { maxInflight = 2 } }) {
    val sub = client("sub") { connect(); subscribe("w", qos = 1); expectSubAck(1) }
    client("pub") {
        connect()
        for (i in 1..4) expectPubAck(publish("w", "m$i", qos = 1))
    }
    val first = sub.expectPublish("w", "m1", qos = 1)
    val second = sub.expectPublish("w", "m2", qos = 1)
    sub.expectNothing() // m3 and m4 wait for a free slot
    sub.puback(first.packetId!!)
    sub.receiveAndAck("w", "m3", qos = 1)
    sub.puback(second.packetId!!)
    sub.receiveAndAck("w", "m4", qos = 1)
    sub.expectNothing()
}

@Test
fun `offline queue keeps the first messages up to its bound`() = withBroker({ limits { offlineQueue = 2 } }) {
    client("p") { connect(clean = false); subscribe("q", qos = 1); expectSubAck(1); disconnect() }.expectClosed()
    client("pub") {
        connect()
        publish("q", "qos 0 is not queued")
        for (i in 1..4) expectPubAck(publish("q", "m$i", qos = 1))
    }
    client("p") {
        connect(clean = false, sessionPresent = true)
        receiveAndAck("q", "m1", qos = 1)
        receiveAndAck("q", "m2", qos = 1)
        expectNothing()
    }
    assertEquals(3, broker.stats.messagesDropped.load())
}

@Test
fun `MQTT-3_2_2-6 a packet above the maximum packet size closes the connection`() = withBroker({ limits { maxPacketSize = 1.KiB } }) {
    client("small") {
        connect()
        expectPubAck(publish("t", "x".repeat(900), qos = 1)) // just below 1 KiB with its header
        publish("t", "x".repeat(2000))
        expectClosed()
    }
    v5("five") {
        connect()
        publish("t", "x".repeat(2000))
        assertEquals(ReasonCode.PacketTooLarge, expectClosed()?.reason)
    }
}

@Test
fun `max clients refuses a new client id but not a takeover`() = withBroker({ limits { maxClients = 1 } }) {
    client("one") { connect() }
    client("two") { connect(expect = ReasonCode.ServerUnavailable); expectClosed() }
    v5("two") { connect(expect = ReasonCode.ServerBusy); expectClosed() }
    client("one") { connect() } // the same id: a takeover does not count twice
}

@Test
fun `a connection without CONNECT is closed after the connect timeout`() = withBroker({ limits { connectTimeout = 300.milliseconds } }) {
    TestClient(dial("tcp", address), "silent").expectClosed()
}

/** A subscriber that reads nothing while [publisher] sends [count] large messages; returns after the broker routed them all. */
private fun TestBroker.flood(qos: Int, count: Int = 100) {
    client("pub") {
        connect()
        val payload = ByteArray(1_000_000)
        for (i in 1..count) send(Publish("slow", payload, Qos.of(qos)!!, false, false, if (qos == 0) null else nextPacketId(), null))
        if (qos == 1) repeat(count) { expectPubAck() }
        expectNothing() // the PINGREQ is read after the last PUBLISH: everything is routed, and the publisher was never blocked
    }
}

/** Reads what the slow subscriber got until the PINGRESP; returns the number of PUBLISH packets. */
private fun TestClient.drain(): Int {
    send(mqqt.codec.PingReq)
    var n = 0
    while (receive() is Publish) n++
    return n
}

@Test
fun `slow QoS 0 subscriber loses messages and stays connected (DropQos0ThenDisconnect)`() = withBroker({
    limits { maxPacketSize = 2.MiB; outboundQueue = 4 }
}) {
    val slow = client("slow") { connect(); subscribe("slow"); expectSubAck(0) }
    flood(qos = 0)
    assertEquals(0, broker.stats.slowDisconnects.load())
    assertTrue(broker.stats.messagesDropped.load() > 0, "QoS 0 messages are dropped")
    val got = slow.drain()
    assertTrue(got in 1..<100, "got $got of 100")
}

@Test
fun `slow QoS 1 subscriber is disconnected (DropQos0ThenDisconnect)`() = withBroker({
    limits { maxPacketSize = 2.MiB; outboundQueue = 4; maxInflight = 1000 }
}) {
    client("slow") { connect(); subscribe("slow", qos = 1); expectSubAck(1) }
    flood(qos = 1)
    assertEquals(1, broker.stats.slowDisconnects.load())
}

@Test
fun `slow QoS 0 subscriber is disconnected (Disconnect)`() = withBroker({
    limits { maxPacketSize = 2.MiB; outboundQueue = 4; onFullQueue = OnFullQueue.Disconnect }
}) {
    client("slow") { connect(); subscribe("slow"); expectSubAck(0) }
    flood(qos = 0)
    assertEquals(1, broker.stats.slowDisconnects.load())
}

@Test
fun `slow QoS 1 subscriber stays connected and keeps its messages in flight (Drop)`() = withBroker({
    limits { maxPacketSize = 2.MiB; outboundQueue = 4; maxInflight = 1000; onFullQueue = OnFullQueue.Drop }
}) {
    val slow = client("slow") { connect(); subscribe("slow", qos = 1); expectSubAck(1) }
    flood(qos = 1)
    assertEquals(0, broker.stats.slowDisconnects.load())
    assertEquals(100, broker.sessionOf("slow")!!.inflightCount, "unsent QoS 1 messages stay in flight for the resend")
    assertTrue(slow.drain() < 100)
}

@Test
fun `a stopped broker leaves no goroutines behind`() {
    val before = goroutines()
    withBroker {
        val subs = (1..10).map { i -> client("s$i") { connect(clean = i % 2 == 0); subscribe("g/#", qos = 1); expectSubAck(1) } }
        client("pub") { connect(); for (i in 1..5) expectPubAck(publish("g/$i", "m", qos = 1)) }
        subs[0].drop()
        subs[1].disconnect()
        v5("five") { connect() }
    }
    // the connection goroutines end before serve returns; the last instructions of a few run after it: yield, no clock
    var left = goroutines()
    for (i in 1..10_000) {
        if (left <= before) break
        gosched()
        left = goroutines()
    }
    assertTrue(left <= before, "goroutines: $before before, $left after")
}
