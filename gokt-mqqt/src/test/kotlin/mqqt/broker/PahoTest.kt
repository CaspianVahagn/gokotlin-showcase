package mqqt.broker

import go.github.com.eclipse.paho.mqtt.golang.Client
import go.github.com.eclipse.paho.mqtt.golang.ClientOptions
import go.github.com.eclipse.paho.mqtt.golang.Message
import go.github.com.eclipse.paho.mqtt.golang.Token
import go.github.com.eclipse.paho.mqtt.golang.newClient
import go.github.com.eclipse.paho.mqtt.golang.newClientOptions
import gokotlin.concurrent.onAfter
import gokotlin.concurrent.seconds
import kotlin.test.*

// paho.mqtt.golang (a Go MQTT 3.1.1 client) driven from Kotlin against the broker: the interop showcase of the tests.

private fun Token?.await() {
    val t = this!!
    assertTrue(t.waitTimeout(5.seconds), "paho token timed out")
    t.error() // the Go error of the token is thrown as a GoError
}

private fun TestBroker.paho(id: String, clean: Boolean = true, configure: (ClientOptions) -> Unit = {}): Client {
    val o = newClientOptions()
        .addBroker("tcp://$address")
        .setClientID(id)
        .setCleanSession(clean)
        .setAutoReconnect(false)
        .setOrderMatters(true)
    configure(o)
    val c = newClient(o)!!
    c.connect().await()
    return c
}

/** Receives the next message of [ch] or fails after 5 s. */
private fun next(ch: Chan<Message>): Message {
    select {
        onReceive(ch) { m -> return m }
        onAfter(5.seconds) { }
    }
    fail("no message within 5 s")
}

@Test
fun pahoQos012AndRetained() = withBroker {
    val received = Chan<Message>(16)
    val sub = paho("paho-sub")
    sub.subscribe("paho/#", 2u) { _, m -> received.send(m) }.await()
    val pub = paho("paho-pub")
    for (q in 0..2) pub.publish("paho/q$q", q.toUByte(), false, "payload $q").await()
    for (q in 0..2) {
        val m = next(received)
        assertEquals("paho/q$q", m.topic())
        assertEquals("payload $q", m.payload().decodeToString())
        assertEquals(q, m.qos().toInt())
        assertFalse(m.retained())
    }
    pub.publish("paho/retained", 1u, true, "kept").await()
    assertEquals("kept", next(received).payload().decodeToString())

    val lateMessages = Chan<Message>(4)
    val late = paho("paho-late")
    late.subscribe("paho/retained", 1u) { _, m -> lateMessages.send(m) }.await()
    val r = next(lateMessages)
    assertEquals("kept", r.payload().decodeToString())
    assertTrue(r.retained(), "[MQTT-3.3.1-6] a retained copy has retain set")
    for (c in listOf(sub, pub, late)) c.disconnect(100u)
}

@Test
fun pahoTakeoverSendsTheWill() = withBroker {
    val wills = Chan<Message>(4)
    val watcher = paho("paho-watch")
    watcher.subscribe("paho/will", 1u) { _, m -> wills.send(m) }.await()
    val first = paho("paho-same") { it.setWill("paho/will", "taken over", 1u, false) }
    // the same client id again: the broker closes the first connection ([MQTT-3.1.4-3]), whose will goes out
    val second = paho("paho-same")
    assertEquals("taken over", next(wills).payload().decodeToString())
    assertTrue(second.isConnected())
    second.disconnect(100u)
    first.disconnect(0u)
    watcher.disconnect(100u)
}
