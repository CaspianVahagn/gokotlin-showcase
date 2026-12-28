package mqqt.broker

import go.time.Duration
import gokotlin.concurrent.AtomicLong
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.onAfter
import gokotlin.concurrent.seconds
import mqqt.codec.ReasonCode
import mqqt.config.BrokerBuilder
import mqqt.store.MemoryStore
import mqqt.store.Store
import mqqt.testkit.TestClient
import mqqt.testkit.describe
import kotlin.test.*

/**
 * A [MemoryStore] whose commits wait for the test, as a batched store's would: [awaitCommit] reports on [waiting] and
 * returns when the test calls [release] (`false`: the commit failed). [commits] counts the commits that succeeded.
 * [open] lets every wait through, so that a failing test can stop its broker (see [withGatedBroker]).
 */
class GatedStore(private val inner: Store = MemoryStore()) : Store by inner {
    val waiting = Chan<Unit>(16)
    private val gate = Chan<Boolean>(16)
    private val opened = Chan<Unit>()
    val commits = AtomicLong()

    override val commitsLater: Boolean get() = true

    override fun awaitCommit(signal: Chan<Boolean>, failedBefore: Long): Boolean {
        waiting.send(Unit)
        var ok = true
        select {
            onReceive(gate) { ok = it }
            onReceive(opened) { }
        }
        if (ok) commits.add(1)
        return ok
    }

    fun release(ok: Boolean = true) = gate.send(ok)

    fun open() = opened.close()

    /** The broker waits for a commit now (its reader is inside [awaitCommit]). */
    fun expectWait() {
        select {
            onReceive(waiting) { }
            onAfter(2.seconds) { fail("the broker did not wait for the store's commit") }
        }
    }

    /** No ack waited for a commit so far: a wait would have been reported before the ack went out. */
    fun expectNoWait() {
        select {
            onReceive(waiting) { fail("the broker waited for a commit") }
            default { }
        }
    }
}

/**
 * Nothing arrives within [d]. The reader of the broker waits in the store, so the PINGREQ round trip of `expectNothing`
 * cannot prove silence here; the wait only bounds the test, a correct broker sends nothing however long it is.
 */
private fun TestClient.expectSilence(d: Duration) {
    val saved = timeout
    timeout = d
    try {
        val p = try {
            receive()
        } catch (e: Exception) {
            null // the read deadline: nothing came
        }
        if (p != null) fail("$clientId: expected nothing before the commit, got ${p.describe()}")
    } finally {
        timeout = saved
    }
}

/** A broker on a [GatedStore]; the gate opens at the end, also when the test fails, so the broker's readers can stop. */
private inline fun withGatedBroker(crossinline configure: BrokerBuilder.() -> Unit = {}, block: TestBroker.(GatedStore) -> Unit) {
    val store = GatedStore()
    withBroker(configure, store = store) {
        try {
            block(store)
        } finally {
            store.open()
        }
    }
}

@Test
fun `the PUBACK of a message queued for an offline persistent session waits for the commit`() {
    withGatedBroker { store ->
        client("offline") { connect(clean = false); subscribe("q/#", qos = 1); expectSubAck(1); disconnect() }.expectClosed()
        client("pub") {
            connect()
            val id = publish("q/1", "kept", qos = 1)
            store.expectWait()
            expectSilence(200.milliseconds)
            assertEquals(0L, store.commits.load(), "no commit yet")
            store.release()
            expectPubAck(id)
            assertEquals(1L, store.commits.load())
        }
        client("offline") { connect(clean = false, sessionPresent = true); receiveAndAck("q/1", "kept", qos = 1) }
    }
}

@Test
fun `the PUBREC of a retained QoS 2 message waits for the commit, PUBCOMP does not`() {
    withGatedBroker { store ->
        client("pub") {
            connect()
            val id = publish("state", "on", qos = 2, retain = true)!!
            store.expectWait()
            expectSilence(200.milliseconds)
            store.release()
            expectPubRec(id)
            pubrel(id)
            expectPubComp(id)
            store.expectNoWait()
        }
    }
}

@Test
fun `the PUBACK of a message in flight to an online persistent session waits for the commit`() {
    withGatedBroker { store ->
        val sub = client("sub") { connect(clean = false); subscribe("live", qos = 1); expectSubAck(1) }
        client("pub") {
            connect()
            val id = publish("live", "m", qos = 1)
            store.expectWait()
            sub.expectPublish("live", "m", qos = 1) // delivered before the commit: at least once
            expectSilence(100.milliseconds)
            store.release()
            expectPubAck(id)
        }
    }
}

@Test
fun `a message that the store does not keep and QoS 0 are acknowledged without waiting`() {
    withGatedBroker { store ->
        val sub = client("clean") { connect(clean = true); subscribe("t/#", qos = 1); expectSubAck(1) }
        client("pub") {
            connect()
            expectPubAck(publish("t/1", "not stored", qos = 1)) // a clean session's in-flight message is not stored
            expectPubAck(publish("nobody", "no subscriber", qos = 1))
            publish("t/r", "retained, QoS 0", qos = 0, retain = true) // stored, but there is no ack to hold
            expectNothing() // the PINGREQ after it is answered at once
        }
        sub.receiveAndAck("t/1", "not stored", qos = 1)
        sub.expectPublish("t/r", "retained, QoS 0", qos = 0)
        store.expectNoWait()
    }
}

@Test
fun `a failed commit is not acknowledged and closes the connection`() {
    withGatedBroker { store ->
        client("offline") { connect(clean = false); subscribe("q", qos = 1); expectSubAck(1); disconnect() }.expectClosed()
        client("pub") {
            connect()
            publish("q", "lost", qos = 1)
            store.expectWait()
            store.release(ok = false)
            expectClosed() // no PUBACK: the client sends the message again when it reconnects
        }
        v5("pub5") {
            connect()
            publish("q", "lost", qos = 1)
            store.expectWait()
            store.release(ok = false)
            assertEquals(ReasonCode.UnspecifiedError, expectClosed()?.reason)
        }
    }
}

@Test
fun `ackAfterCommit = false acknowledges a stored message at once`() {
    withGatedBroker({ store(memory()) { ackAfterCommit = false } }) { store ->
        client("offline") { connect(clean = false); subscribe("q", qos = 1); expectSubAck(1); disconnect() }.expectClosed()
        client("pub") {
            connect()
            expectPubAck(publish("q", "fast", qos = 1))
            store.expectNoWait()
        }
    }
}
