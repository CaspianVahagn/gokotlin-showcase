package natsgokt.server

import go.context.background
import go.errors.new as newError
import go.net.Addr
import go.net.Conn
import go.net.Listener
import go.net.dial
import go.net.errClosed
import go.net.listen
import go.time.now
import go.time.since
import go.time.sleep
import gokotlin.concurrent.*
import natsgokt.config.serverOptions
import natsgokt.testkit.Session
import kotlin.test.*

/** [real] whose `accept` fails while [failing] (with `net.ErrClosed` when [closed]): a process without a free file descriptor. */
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

/** Serves from [listener] in the background while [block] runs; the time the stop of the server took. */
private inline fun serving(listener: Listener, block: () -> Unit): go.time.Duration {
    val server = Server(serverOptions { listen("127.0.0.1", 0) })
    val (ctx, cancel) = background().withCancel()
    val done = Chan<Unit>()
    kotlin.go {
        try {
            server.serve(ctx, listener)
        } finally {
            done.close()
        }
    }
    try {
        block()
    } finally {
        cancel()
    }
    val stopped = now()
    done.receive()
    return since(stopped)
}

private fun expectServed(listener: Listener) {
    val s = Session(dial("tcp", listener.addr().toString()), 3.seconds)
    try {
        s.expectInfo()
    } finally {
        s.conn.close()
    }
}

@Test
fun aFailingAcceptPausesAndServesAgain() {
    val listener = FlakyListener(listen("tcp", "127.0.0.1:0"))
    serving(listener) {
        sleep(500.milliseconds)
        // pauses of 10, 20, 40, 80, 160, 320 ms: six attempts, without the pause millions
        val attempts = listener.attempts.load()
        assertTrue(attempts in 2L..8L, "$attempts attempts in 500 ms")

        listener.failing.store(false)
        expectServed(listener)

        // the successful accept started the pause over: 10, 20, 40, 80 ms, not the 640 ms it had reached
        listener.failing.store(true)
        val before = listener.attempts.load()
        expectServed(listener) // taken by the accept that already waits
        sleep(300.milliseconds)
        val again = listener.attempts.load() - before
        assertTrue(again >= 3L, "$again attempts in 300 ms after a success")
    }
}

@Test
fun aStopEndsTheAcceptPauseAtOnce() {
    val listener = FlakyListener(listen("tcp", "127.0.0.1:0"))
    val took = serving(listener) {
        sleep(700.milliseconds) // inside the pause of 640 ms that lasts until 1270 ms
    }
    assertTrue(took < 300.milliseconds, "stop took $took")
}

@Test
fun aClosedListenerEndsTheAcceptLoop() {
    val listener = FlakyListener(listen("tcp", "127.0.0.1:0"), closed = true)
    serving(listener) {
        sleep(200.milliseconds)
        assertEquals(1L, listener.attempts.load())
    }
}
