package natsgokt.server

import go.context.background
import go.net.Addr
import go.net.Conn
import go.net.Listener
import go.net.listen
import go.sync.Mutex
import go.time.Time
import gokotlin.concurrent.*
import natsgokt.config.serverOptions
import natsgokt.testkit.Session
import go.net.dial
import kotlin.test.*

// What a connection that fails leaves in the log: a programming error one line, the ordinary ends none.

/** The lines the server logs. */
private class Log {
    private val lock = Mutex()
    private val all = mutableListOf<String>()

    fun add(line: String) {
        lock.withLock { all.add(line) }
    }

    fun lines(): List<String> = lock.withLock { all.toList() }
}

/** Which call of a [BrokenConn] fails. */
private enum class Broken { Nothing, Read, Write }

/** [real] whose `read` or `write` fails like a programming error in the code that handles the connection. */
private class BrokenConn(private val real: Conn, private val broken: Broken) : Conn {
    override fun read(p: ByteArray): Int {
        if (broken == Broken.Read) throw IllegalStateException("broken\nread")
        return real.read(p)
    }

    override fun write(p: ByteArray): Int {
        if (broken == Broken.Write) throw IllegalStateException("broken write")
        return real.write(p)
    }

    override fun close() {
        real.close()
    }

    override fun localAddr(): Addr? = real.localAddr()

    override fun remoteAddr(): Addr? = real.remoteAddr()

    override fun setDeadline(t: Time) {
        real.setDeadline(t)
    }

    override fun setReadDeadline(t: Time) {
        real.setReadDeadline(t)
    }

    override fun setWriteDeadline(t: Time) {
        real.setWriteDeadline(t)
    }
}

/** Accepts from [real] and breaks every connection in the way of [broken]. */
private class BrokenListener(private val real: Listener, private val broken: Broken) : Listener {
    override fun accept(): Conn = BrokenConn(real.accept(), broken)

    override fun close() {
        real.close()
    }

    override fun addr(): Addr = real.addr()
}

/** Serves broken connections while [block] runs with the address; the lines of the log after the stop of the server. */
private inline fun logOf(broken: Broken, block: (String) -> Unit): List<String> {
    val log = Log()
    val listener = BrokenListener(listen("tcp", "127.0.0.1:0"), broken)
    val server = Server(serverOptions { listen("127.0.0.1", 0) })
    server.log = { log.add(it) }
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
        block(listener.addr().toString())
    } finally {
        cancel()
        done.receive()
    }
    return log.lines()
}

/** Reads until the server closed the connection of [s]. */
private fun expectClosed(s: Session) {
    val buf = ByteArray(1024)
    s.conn.setReadDeadline(go.time.now().add(2.seconds))
    val e = assertFailsWith<GoError> { while (true) s.conn.read(buf) }
    assertFalse(e.message.contains("timeout"), "not closed: ${e.message}")
    s.conn.close()
}

@Test
fun anExceptionWhileReadingIsOneLogLine() {
    val lines = logOf(Broken.Read) { address -> expectClosed(Session(dial("tcp", address), 2.seconds)) }
    assertEquals(1, lines.size, lines.toString())
    assertContains(lines[0], "nats-gokt: client 1 (127.0.0.1:")
    assertContains(lines[0], "failed: IllegalStateException: broken read at ")
    assertContains(lines[0], ".kt:")
    assertFalse(lines[0].contains("\n"), lines[0])
}

@Test
fun anExceptionWhileWritingIsOneLogLine() {
    val lines = logOf(Broken.Write) { address -> expectClosed(Session(dial("tcp", address), 2.seconds)) }
    assertEquals(1, lines.size, lines.toString())
    assertContains(lines[0], "failed: IllegalStateException: broken write at ")
}

@Test
fun theOrdinaryEndsOfAConnectionAreNotLogged() {
    val lines = logOf(Broken.Nothing) { address ->
        // closed by the client, at once and after CONNECT
        dial("tcp", address).close()
        val gone = Session(dial("tcp", address), 2.seconds)
        gone.expectInfo()
        gone.send("CONNECT $QUIET_CONNECT")
        gone.conn.close()

        // broken input: an unknown op, half an op, bad JSON
        for (input in listOf("FROB", "CONNECT {", "PUB a b c d")) {
            val s = Session(dial("tcp", address), 2.seconds)
            s.expectInfo()
            s.send(input)
            expectClosed(s)
        }
        val half = Session(dial("tcp", address), 2.seconds)
        half.expectInfo()
        half.conn.write("PUB a 10\r\nabc".encodeToByteArray())
        half.conn.close()

        // still connected when the server stops
        val open = Session(dial("tcp", address), 2.seconds)
        open.expectInfo()
    }
    assertEquals(emptyList<String>(), lines)
}
