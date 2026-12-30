package mqqt.broker

import go.context.background
import go.errors.new as newError
import go.net.Addr
import go.net.Conn
import go.net.Listener
import go.net.errClosed
import go.net.listen
import go.time.now
import go.time.since
import go.time.sleep
import gokotlin.concurrent.*
import mqqt.config.brokerOptions
import mqqt.testkit.client
import kotlin.test.*

// An accept that keeps failing (no file descriptor is free): the loop waits between its attempts.

/** [real] whose `accept` fails while [failing] (with `net.ErrClosed` when [closed]). */
private class FlakyListener(private val real: Listener, private val closed: Boolean = false) : Listener {
    val failing = AtomicBoolean(true)
    val attempts = AtomicLong()

    override fun accept(): Conn {
        if (failing.load()) {
            attempts.add(1)
            if (closed) throw errClosed!!
            newError("too many open files") // a Go function whose only result is an error: the call throws it
        }
        return real.accept()
    }

    override fun close() {
        real.close()
    }

    override fun addr(): Addr = real.addr()
}

/** Runs the accept loop of a broker over [listener] while [block] runs; the time the stop of the broker took. */
private inline fun accepting(listener: Listener, block: () -> Unit): go.time.Duration {
    val broker = Broker(brokerOptions { listen(tcp("127.0.0.1:0")); sysInterval = 0.seconds })
    val done = Chan<Unit>()
    kotlin.go {
        try {
            group(background()) { _ ->
                val g = this
                go { broker.acceptLoop(listener, g) }
            }
        } finally {
            done.close()
        }
    }
    try {
        block()
    } finally {
        broker.shutdown()
    }
    val stopped = now()
    done.receive()
    listener.close()
    return since(stopped)
}

private fun expectServed(listener: Listener, id: String) {
    val c = client(listener.addr().string(), id)
    c.connect()
    c.disconnect()
}

@Test
fun aFailingAcceptPausesAndServesAgain() {
    val listener = FlakyListener(listen("tcp", "127.0.0.1:0"))
    // the broker does not know this listener: the test closes it, which ends the accept that waits
    val broker = Broker(brokerOptions { listen(tcp("127.0.0.1:0")); sysInterval = 0.seconds })
    group {
        val g = this
        go { broker.acceptLoop(listener, g) }
        try {
            sleep(500.milliseconds)
            // pauses of 10, 20, 40, 80, 160, 320 ms: six attempts, without the pause millions
            val attempts = listener.attempts.load()
            assertTrue(attempts in 2L..8L, "$attempts attempts in 500 ms")

            listener.failing.store(false)
            expectServed(listener, "c1")

            // the successful accept started the pause over: 10, 20, 40, 80 ms, not the 640 ms it had reached
            listener.failing.store(true)
            val before = listener.attempts.load()
            expectServed(listener, "c2") // taken by the accept that already waits
            sleep(300.milliseconds)
            val again = listener.attempts.load() - before
            assertTrue(again >= 3L, "$again attempts in 300 ms after a success")
        } finally {
            broker.shutdown()
            listener.close()
        }
    }
}

@Test
fun aStopEndsTheAcceptPauseAtOnce() {
    val listener = FlakyListener(listen("tcp", "127.0.0.1:0"))
    val took = accepting(listener) {
        sleep(700.milliseconds) // inside the pause of 640 ms that lasts until 1270 ms
    }
    assertTrue(took < 300.milliseconds, "stop took $took")
}

@Test
fun aClosedListenerEndsTheAcceptLoop() {
    val listener = FlakyListener(listen("tcp", "127.0.0.1:0"), closed = true)
    accepting(listener) {
        sleep(200.milliseconds)
        assertEquals(1L, listener.attempts.load())
    }
}
