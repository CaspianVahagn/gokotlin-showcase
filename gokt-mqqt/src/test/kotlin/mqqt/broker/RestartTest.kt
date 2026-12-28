package mqqt.broker

import go.testing.T
import gokotlin.testing.subtest
import mqqt.codec.PacketId
import mqqt.codec.Properties
import mqqt.config.BrokerBuilder
import mqqt.store.MemoryStore
import mqqt.store.Store
import kotlin.test.*

/** Runs [block] twice per store kind: `restart { }` starts the broker again on the same data. */
private fun forEachStore(t: T, block: (restart: (TestBroker.() -> Unit) -> Unit) -> Unit) {
    t.subtest("memory") { _ ->
        val store: Store = MemoryStore()
        block { b -> withBroker(store = store, block = b) }
    }
    t.subtest("sqlite") { st ->
        val path = st.tempDir() + "/mqtt.db"
        val configure: BrokerBuilder.() -> Unit = { store(sqlite(path)) }
        block { b -> withBroker(configure, block = b) }
    }
}

@Test
fun `persistent sessions, queued and unacknowledged messages and retained messages survive a restart`(t: T) = forEachStore(t) { run ->
    run {
        client("offline") { connect(clean = false); subscribe("news/#", qos = 1); expectSubAck(1); disconnect() }.expectClosed()
        val unacked = client("unacked") { connect(clean = false); subscribe("work", qos = 2); expectSubAck(2) }
        v5("five") { connect(clean = false, properties = sessionExpiry(3600)); subscribe("five/+", qos = 1); expectSubAck(1); disconnect() }.expectClosed()
        val inbound = client("inbound") { connect(clean = false); subscribe("in", qos = 2); expectSubAck(2) }
        client("pub") {
            connect()
            expectPubAck(publish("news/1", "queued one", qos = 1))
            expectPubAck(publish("news/2", "queued two", qos = 1))
            expectPubAck(publish("five/a", "for five", qos = 1))
            val id = publish("work", "in flight", qos = 2)!!
            expectPubRec(id)
            pubrel(id)
            expectPubComp(id)
            expectPubAck(publish("state", "retained", qos = 1, retain = true))
        }
        unacked.expectPublish("work", "in flight", qos = 2) // received, not acknowledged
        client("p2") {
            connect(clean = false)
            expectPubRec(publish("in", "exactly once", qos = 2, id = PacketId(77))) // no PUBREL before the restart
        }
        inbound.receiveAndAck("in", "exactly once", qos = 2)
        // the broker closes after it has handled the PUBCOMP: a shutdown before that keeps the message in flight, and the
        // restarted broker rightly resends PUBREL (5.0 section 4.4)
        inbound.disconnect()
        inbound.expectClosed()
    }
    run {
        client("offline") {
            connect(clean = false, sessionPresent = true)
            receiveAndAck("news/1", "queued one", qos = 1)
            receiveAndAck("news/2", "queued two", qos = 1)
            expectNothing()
        }
        client("unacked") {
            connect(clean = false, sessionPresent = true)
            val p = expectPublish("work", "in flight", qos = 2, dup = true) // [MQTT-4.4.0-1]
            ack(p)
        }
        v5("five") {
            connect(clean = false, sessionPresent = true, properties = sessionExpiry(3600))
            receiveAndAck("five/a", "for five", qos = 1)
        }
        client("late") {
            connect()
            subscribe("state"); expectSubAck(0)
            expectPublish("state", "retained", retain = true)
        }
        client("pub") { connect(sessionPresent = false) } // a clean session is not stored
        val inbound = client("inbound") { connect(clean = false, sessionPresent = true) }
        client("p2") {
            connect(clean = false, sessionPresent = true)
            // the resent QoS 2 PUBLISH is known (method B, 4.3.3): acknowledged, not routed again
            expectPubRec(publish("in", "exactly once", qos = 2, dup = true, id = PacketId(77)))
            pubrel(PacketId(77))
            expectPubComp(PacketId(77))
        }
        inbound.expectNothing()
    }
}

@Test
fun `a clean connection deletes the stored session`(t: T) = forEachStore(t) { run ->
    run {
        client("p") { connect(clean = false); subscribe("a", qos = 1); expectSubAck(1) }
        client("p") { connect(clean = true, sessionPresent = false) } // [MQTT-3.1.2-6]
    }
    run {
        client("p") { connect(clean = false, sessionPresent = false) }
        assertEquals(0, broker.subscriptions.size)
    }
}

fun sessionExpiry(seconds: Long): Properties = Properties().apply { sessionExpiry = seconds }
