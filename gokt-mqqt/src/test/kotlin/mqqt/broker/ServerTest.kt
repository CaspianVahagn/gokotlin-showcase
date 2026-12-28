package mqqt.broker

import go.io.readAll
import go.net.http.get
import gokotlin.concurrent.milliseconds
import mqqt.codec.ReasonCode
import mqqt.session.ClientInfo
import mqqt.session.Message
import mqqt.codec.Publish
import kotlin.test.*

private val users: mqqt.config.BrokerBuilder.() -> Unit = {
    auth {
        user("alice", "secret")
        user("watcher", "w")
    }
    acl {
        "alice" may { pubsub("a/#") }
        "watcher" may { subscribe("#") }
        fallback = Deny
    }
}

@Test
fun `MQTT-3_1_4-2 a wrong password is refused with CONNACK 5 (3_1_1) and 0x86 (5_0)`() = withBroker(users) {
    client("c") { connect(username = "alice", password = "wrong", expect = ReasonCode.NotAuthorized); expectClosed() }
    client("c") { connect(expect = ReasonCode.NotAuthorized); expectClosed() } // no anonymous clients when users are configured
    v5("c") { connect(username = "alice", password = "wrong", expect = ReasonCode.BadUserNameOrPassword); expectClosed() }
    client("c") { connect(username = "alice", password = "secret") }
}

@Test
fun `MQTT-3_3_5-2 an unauthorized PUBLISH is acknowledged and dropped, 5_0 says 0x87`() = withBroker(users) {
    val watcher = client("w") { connect(username = "watcher", password = "w"); subscribe("#", qos = 1); expectSubAck(1) }
    client("alice3") {
        connect(username = "alice", password = "secret")
        expectPubAck(publish("b/denied", "x", qos = 1))
        expectPubAck(publish("a/allowed", "3.1.1", qos = 1))
    }
    v5("alice5") {
        connect(username = "alice", password = "secret")
        expectPubAck(publish("b/denied", "x", qos = 1), ReasonCode.NotAuthorized)
        expectPubRec(publish("b/denied", "x", qos = 2), ReasonCode.NotAuthorized)
        expectPubAck(publish("a/allowed", "5.0", qos = 1))
    }
    watcher.receiveAndAck("a/allowed", "3.1.1")
    watcher.receiveAndAck("a/allowed", "5.0")
    watcher.expectNothing()
}

@Test
fun `MQTT-3_9_3 an unauthorized filter gets 0x80 (3_1_1) and 0x87 (5_0)`() = withBroker(users) {
    client("alice3") { connect(username = "alice", password = "secret"); subscribeAll("a/+" to 1, "b/#" to 1); expectSubAck(1, 0x80) }
    v5("alice5") { connect(username = "alice", password = "secret"); subscribeAll("a/+" to 1, "b/#" to 1); expectSubAck(1, 0x87) }
}

@Test
fun `a will is a publish of its client and needs the same ACL`() = withBroker(users) {
    val watcher = client("w") { connect(username = "watcher", password = "w"); subscribe("#"); expectSubAck(0) }
    client("d1") { connect(username = "alice", password = "secret", will = will("b/will", "denied")) }.drop()
    client("d2") { connect(username = "alice", password = "secret", will = will("a/will", "allowed")) }.drop()
    watcher.expectPublish("a/will", "allowed")
}

@Test
fun `hooks see connects, publishes, subscribes and disconnects; a failing hook does not end the connection`() {
    val events = Chan<String>(32)
    withBroker({
        hooks {
            onConnect { c: ClientInfo -> events.send("connect ${c.id}") }
            onPublish(filter("sensors/#")) { m: Message -> events.send("publish ${m.topic} ${m.payload.decodeToString()}") }
            onPublish(filter("fail/#")) { _: Message -> error("hook failed") }
            onSubscribe { c: ClientInfo, f: String -> events.send("subscribe ${c.id} $f") }
            onDisconnect { c: ClientInfo -> events.send("disconnect ${c.id}") }
        }
    }) {
        client("h") {
            connect()
            assertEquals("connect h", events.receive())
            subscribe("x/+"); expectSubAck(0)
            assertEquals("subscribe h x/+", events.receive())
            publish("other", "not seen by the hook")
            expectPubAck(publish("sensors/1", "21.5", qos = 1))
            assertEquals("publish sensors/1 21.5", events.receive())
            expectPubAck(publish("fail/1", "boom", qos = 1))
            expectNothing()
            assertEquals(1, broker.stats.hookFailures.load())
            disconnect()
            expectClosed()
        }
        assertEquals("disconnect h", events.receive())
    }
}

@Test
fun `SYS topics are published on the interval, retained, and not matched by #`() = withBroker({ sysInterval = 20.milliseconds }) {
    val all = client("all") { connect(); subscribe("#"); expectSubAck(0) }
    client("sys") {
        connect()
        subscribe("\$SYS/broker/clients/connected"); expectSubAck(0)
        // the retained value may be from before this client connected; a later tick counts both clients
        var value = ""
        for (i in 1..50) {
            value = expect<Publish>().payload.decodeToString()
            if (value == "2") break
        }
        assertEquals("2", value)
        subscribe("\$SYS/broker/version"); expectSubAck(0)
        expectPublish("\$SYS/broker/version", BROKER_VERSION, retain = true)
    }
    all.expectNothing() // [MQTT-4.7.2-1]
}

@Test
fun `only SYS names are the broker's own, other dollar topics are delivered and retained`() = withBroker {
    client("sub") {
        connect()
        subscribe("\$app/#"); expectSubAck(0)
        subscribe("\$share/g/\$app/x"); expectSubAck(0)
        val all = client("all") { connect(); subscribe("#"); expectSubAck(0) }
        client("pub") {
            connect()
            for (name in listOf("\$SYS/own", "\$sys/own", "\$SYSTEM")) expectPubAck(publish(name, "dropped", qos = 1, retain = true))
            expectPubAck(publish("\$app/x", "kept", qos = 1, retain = true))
        }
        expectPublish("\$app/x", "kept") // once: the two matching subscriptions of one client
        expectNothing()
        all.expectNothing() // [MQTT-4.7.2-1]
    }
    assertEquals("kept", broker.retained.get("\$app/x")?.payload?.decodeToString())
    for (name in listOf("\$SYS/own", "\$sys/own", "\$SYSTEM")) assertNull(broker.retained.get(name), name)
}

@Test
fun `GET stats returns the counters as JSON`() = withBroker({ http("127.0.0.1:0") }) {
    client("c1") { connect(); expectPubAck(publish("t", "m", qos = 1)) }
    val resp = get("http://${broker.httpAddress}/stats")
    val body = readAll(resp.body).decodeToString()
    resp.body.close()
    assertEquals(200, resp.statusCode)
    assertTrue(body.contains("\"clientsConnected\":1"), body)
    assertTrue(body.contains("\"messagesReceived\":1"), body)
    assertTrue(body.contains("\"version\":\"$BROKER_VERSION\""), body)
}

@Test
fun `shutdown sends DISCONNECT 0x8B (5_0), closes 3_1_1 clients, and publishes the wills`() = withBroker {
    val five = v5("five") { connect(will = will("w/five", "gone", retain = true)) }
    val three = client("three") { connect(will = will("w/three", "gone", retain = true)) }
    val graceful = client("graceful") { connect(will = will("w/graceful", "gone", retain = true)); disconnect() }
    graceful.expectClosed()
    shutdown()
    assertEquals(ReasonCode.ServerShuttingDown, five.expectClosed()?.reason)
    assertNull(three.expectClosed())
    // [MQTT-3.1.2-8], 5.0 3.1.2.5: the server closed the network connections without a DISCONNECT from the client
    assertEquals("gone", broker.retained.get("w/five")?.payload?.decodeToString())
    assertEquals("gone", broker.retained.get("w/three")?.payload?.decodeToString())
    assertNull(broker.retained.get("w/graceful"))
}
