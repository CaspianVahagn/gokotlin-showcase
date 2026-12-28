package mqqt.broker

import go.context.background
import go.net.closeResult
import go.runtime.numGoroutine
import gokotlin.concurrent.seconds
import gokotlin.concurrent.withCancel
import mqqt.codec.ProtocolVersion
import mqqt.config.BrokerBuilder
import mqqt.config.brokerOptions
import mqqt.testkit.TestClient
import mqqt.testkit.client
import mqqt.store.Store

/** A broker on a free localhost port for one test; [stop] (or the end of [withBroker]) shuts it down and waits. */
class TestBroker(val broker: Broker, val address: String, private val stopBroker: () -> Unit) {
    private val clients = mutableListOf<TestClient>()

    /** `client("c1") { connect(); subscribe("a/+", qos = 1); expectSubAck(1) }` over TCP. */
    fun client(id: String, version: ProtocolVersion = ProtocolVersion.V311, block: TestClient.() -> Unit = {}): TestClient {
        val c = client(address, id, version)
        clients.add(c)
        c.block()
        return c
    }

    fun v5(id: String, block: TestClient.() -> Unit = {}): TestClient = client(id, ProtocolVersion.V5, block)

    /** Stops the broker and leaves the clients' connections alone: what they see of a shutdown. */
    fun shutdown() = stopBroker()

    fun stop() {
        for (c in clients) c.conn.closeResult()
        stopBroker()
    }
}

/** A broker for one test; [store] replaces the store of the options (a [MemoryStore] kept across a restart). */
inline fun withBroker(crossinline configure: BrokerBuilder.() -> Unit = {}, store: Store? = null, block: TestBroker.() -> Unit) {
    val options = brokerOptions {
        listen(tcp("127.0.0.1:0"))
        sysInterval = 0.seconds
        configure()
    }
    val broker = if (store != null) Broker(options, store) else Broker(options)
    val address = broker.bind()[0]
    val (ctx, cancel) = background().withCancel()
    val done = Chan<Unit>()
    kotlin.go {
        try {
            broker.serve(ctx)
        } finally {
            done.close()
        }
    }
    var stopped = false
    val tb = TestBroker(broker, address) {
        if (!stopped) {
            stopped = true
            cancel()
            done.receive()
        }
    }
    try {
        tb.block()
    } finally {
        tb.stop()
    }
}

/** The goroutines of the process, for the leak checks. */
fun goroutines(): Int = numGoroutine()
