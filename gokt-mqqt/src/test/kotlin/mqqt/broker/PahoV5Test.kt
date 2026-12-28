package mqqt.broker

import go.context.background
import go.github.com.eclipse.paho.golang.paho.ClientConfig
import go.github.com.eclipse.paho.golang.paho.SubscribeProperties
import go.github.com.eclipse.paho.golang.paho.Connack
import go.github.com.eclipse.paho.golang.paho.ConnectProperties
import go.github.com.eclipse.paho.golang.paho.Connect
import go.github.com.eclipse.paho.golang.paho.Disconnect
import go.github.com.eclipse.paho.golang.paho.Publish
import go.github.com.eclipse.paho.golang.paho.PublishProperties
import go.github.com.eclipse.paho.golang.paho.Subscribe
import go.github.com.eclipse.paho.golang.paho.SubscribeOptions
import go.github.com.eclipse.paho.golang.paho.newClient
import go.net.dial
import kotlin.test.*

/** A paho.golang (MQTT 5.0) client over TCP: [onMessage] gets every PUBLISH it receives. */
private fun TestBroker.paho5(
    id: String,
    cleanStart: Boolean = true,
    properties: ConnectProperties? = null,
    onConnAck: (Connack) -> Unit = {},
    onMessage: (Publish) -> Unit = {},
): go.github.com.eclipse.paho.golang.paho.Client {
    val cfg = ClientConfig()
    cfg.conn = dial("tcp", address)
    cfg.clientID = id
    cfg.onPublishReceived.add { pr ->
        pr.packet?.let(onMessage)
        Pair(true, null)
    }
    val c = newClient(cfg)
    val connect = Connect()
    connect.clientID = id
    connect.keepAlive = 30u
    connect.cleanStart = cleanStart
    connect.properties = properties
    val ack = c.connect(background(), connect)
    assertEquals(0u, ack.reasonCode.toUInt(), "CONNACK")
    onConnAck(ack)
    return c
}

@Test
fun pahoGolangV5Qos2AndPublishProperties() = withBroker {
    val received = Chan<Publish>(8)
    val sub = paho5("paho-sub") { received.send(it) }
    val s = Subscribe()
    val opt = SubscribeOptions()
    opt.topic = "paho5/#"
    opt.qoS = 2u
    s.subscriptions.add(opt)
    assertEquals(listOf(2), sub.subscribe(background(), s).reasons.toList().map { it.toInt() }) // a Go []byte is a ByteArray, copied into a list to compare

    val pub = paho5("paho-pub")
    for (i in 1..3) {
        val p = Publish()
        p.topic = "paho5/t"
        p.qoS = 2u
        p.payload = "m$i".encodeToByteArray()
        val pp = PublishProperties()
        pp.contentType = "text/plain"
        p.properties = pp
        pub.publish(background(), p)
    }
    for (i in 1..3) {
        val m = received.receive()
        assertEquals("paho5/t", m.topic)
        assertEquals("m$i", m.payload.decodeToString())
        assertEquals(2u.toUByte(), m.qoS)
        assertEquals("text/plain", m.properties?.contentType)
    }
    pub.disconnect(Disconnect())
    sub.disconnect(Disconnect())
}

@Test
fun pahoGolangV5SessionEndsWithItsConnectionWithoutExpiry() = withBroker {
    val received = Chan<Publish>(8)
    val sub = paho5("paho-p", cleanStart = false)
    val s = Subscribe()
    val opt = SubscribeOptions()
    opt.topic = "later"
    opt.qoS = 1u
    s.subscriptions.add(opt)
    sub.subscribe(background(), s)
    sub.disconnect(Disconnect())
    val pub = paho5("paho-pub")
    val p = Publish()
    p.topic = "later"
    p.qoS = 1u
    p.payload = "while away".encodeToByteArray()
    pub.publish(background(), p)
    // 5.0 without a Session Expiry Interval: the session ended with the connection ([MQTT-3.1.2-23]), nothing was kept
    val back = paho5("paho-p", cleanStart = false) { received.send(it) }
    val q = Publish()
    q.topic = "later"
    q.qoS = 1u
    q.payload = "after".encodeToByteArray()
    val s2 = Subscribe()
    s2.subscriptions.add(opt)
    back.subscribe(background(), s2)
    pub.publish(background(), q)
    assertEquals("after", received.receive().payload.decodeToString())
    back.disconnect(Disconnect())
    pub.disconnect(Disconnect())
}

/** CONNECT properties; problem information stays on, as without properties ([MQTT-3.1.2-29] would drop the user properties). */
private fun connectProperties(expirySeconds: UInt): ConnectProperties {
    val p = ConnectProperties()
    p.sessionExpiryInterval = expirySeconds
    p.requestProblemInfo = true
    return p
}

@Test
fun pahoGolangV5SessionExpiryKeepsTheSession() = withBroker {
    val received = Chan<Publish>(8)
    val sub = paho5("paho-kept", cleanStart = false, properties = connectProperties(60u))
    val s = Subscribe()
    val opt = SubscribeOptions()
    opt.topic = "kept"
    opt.qoS = 1u
    s.subscriptions.add(opt)
    sub.subscribe(background(), s)
    sub.disconnect(Disconnect())
    val pub = paho5("paho-pub")
    val p = Publish()
    p.topic = "kept"
    p.qoS = 1u
    p.payload = "while away".encodeToByteArray()
    pub.publish(background(), p)
    var present = false
    val back = paho5("paho-kept", cleanStart = false, properties = connectProperties(60u), onConnAck = { present = it.sessionPresent }) {
        received.send(it)
    }
    assertTrue(present, "session present")
    assertEquals("while away", received.receive().payload.decodeToString())
    back.disconnect(Disconnect())
    pub.disconnect(Disconnect())
}

@Test
fun pahoGolangV5ReceiveMaximumLimitsTheMessagesInFlight() = withBroker {
    val received = Chan<Publish>()
    val props = connectProperties(0u)
    props.receiveMaximum = 1u
    var brokerMaximum = 0
    // the callback blocks on the unbuffered channel, so paho does not acknowledge before the test takes the message
    val sub = paho5("paho-rm", properties = props, onConnAck = { brokerMaximum = it.properties?.receiveMaximum?.toInt() ?: 0 }) {
        received.send(it)
    }
    assertEquals(1024, brokerMaximum, "the Receive Maximum of the broker")
    val s = Subscribe()
    val opt = SubscribeOptions()
    opt.topic = "rm"
    opt.qoS = 1u
    s.subscriptions.add(opt)
    sub.subscribe(background(), s)
    val pub = paho5("paho-pub")
    val p = Publish()
    p.qoS = 1u
    for (i in 1..3) {
        p.topic = "rm"
        p.payload = "m$i".encodeToByteArray()
        pub.publish(background(), p)
    }
    // one more on another topic: the broker's reader takes it only after it has routed the three
    p.topic = "rm-other"
    pub.publish(background(), p)
    val session = broker.sessionOf("paho-rm")!!
    assertEquals(1, session.inflightCount, "in flight")
    assertEquals(2, session.pendingCount, "waiting for the window")
    for (i in 1..3) assertEquals("m$i", received.receive().payload.decodeToString())
    pub.disconnect(Disconnect())
    sub.disconnect(Disconnect())
}

@Test
fun pahoGolangV5TopicAliasesAndUserProperties() = withBroker {
    val received = Chan<Publish>(8)
    val props = connectProperties(0u)
    props.topicAliasMaximum = 10u
    props.user = props.user.add("client", "paho")!!
    var brokerAliases = 0
    val sub = paho5("paho-alias", properties = props, onConnAck = { brokerAliases = it.properties?.topicAliasMaximum?.toInt() ?: 0 }) {
        received.send(it)
    }
    assertEquals(65535, brokerAliases, "the Topic Alias Maximum of the broker")
    val s = Subscribe()
    val opt = SubscribeOptions()
    opt.topic = "alias/#"
    s.subscriptions.add(opt)
    val sp = SubscribeProperties()
    sp.user = sp.user.add("sub", "yes")!!
    s.properties = sp
    // 5.0: the broker answers with the user properties of the SUBSCRIBE (as mochi-mqtt does)
    assertEquals("yes", sub.subscribe(background(), s).properties?.user?.get("sub"), "SUBACK user property")

    val pub = paho5("paho-pub")
    val p = Publish()
    p.topic = "alias/t"
    p.payload = "x".encodeToByteArray()
    val pp = PublishProperties()
    pp.user = pp.user.add("k", "v")!!.add("k2", "v2")!!
    p.properties = pp
    pub.publish(background(), p)
    pub.publish(background(), p)
    // both carry the broker's alias 1; paho fills in the topic of the second, which the broker sends as the alias alone
    // ([MQTT-3.3.2-8..12]; an alias that it did not send with a topic before would end the connection)
    repeat(2) {
        val m = received.receive()
        assertEquals("alias/t", m.topic)
        assertEquals(1, m.properties?.topicAlias?.toInt())
        assertEquals("v", m.properties?.user?.get("k"))
        assertEquals("v2", m.properties?.user?.get("k2"))
    }
    pub.disconnect(Disconnect())
    sub.disconnect(Disconnect())
}
