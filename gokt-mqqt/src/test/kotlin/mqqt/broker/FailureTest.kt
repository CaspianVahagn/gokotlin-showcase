package mqqt.broker

import go.context.background
import go.net.Addr
import go.net.Conn
import go.net.dial
import go.net.pipe
import go.sync.Mutex
import go.time.Time
import go.time.now
import go.time.since
import go.time.sleep
import gokotlin.concurrent.*
import mqqt.codec.Publish
import mqqt.codec.Qos
import kotlin.test.*

// The stop with connections that have sent nothing, and what a connection that fails leaves in the log.

/** The lines the broker logs. */
private class Log {
    private val lock = Mutex()
    private val all = mutableListOf<String>()

    fun add(line: String) {
        lock.withLock { all.add(line) }
    }

    fun lines(): List<String> = lock.withLock { all.toList() }
}

/** [real] whose `read` (with [onRead]) or `write` fails like a programming error in the code that handles the connection. */
private class BrokenConn(private val real: Conn, private val onRead: Boolean) : Conn {
    override fun read(p: ByteArray): Int {
        if (onRead) throw IllegalStateException("broken\nread")
        return real.read(p)
    }

    override fun write(p: ByteArray): Int {
        if (!onRead) throw IllegalStateException("broken write")
        return real.write(p)
    }

    override fun close() {
        real.close()
    }

    override fun localAddr(): Addr? = real.localAddr()

    override fun remoteAddr(): Addr = real.remoteAddr()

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

/** CONNECT, 3.1.1 (or protocol [level]), clean session, no client id. */
private fun connectPacket(level: Int = 4): ByteArray =
    byteArrayOf(0x10, 12, 0, 4, 'M'.code.toByte(), 'Q'.code.toByte(), 'T'.code.toByte(), 'T'.code.toByte(), level.toByte(), 2, 0, 60, 0, 0)

/** Reads until the broker closed [conn]. */
private fun expectClosed(conn: Conn) {
    val buf = ByteArray(64)
    runCatching { conn.setReadDeadline(now().add(2.seconds)) } // a closed pipe refuses it
    val e = assertFailsWith<GoError> { while (true) conn.read(buf) }
    assertFalse(e.message.contains("timeout"), "not closed: ${e.message}")
    conn.close()
}

private inline fun until(what: String, condition: () -> Boolean) {
    val deadline = now().add(3.seconds)
    while (!condition()) {
        assertTrue(now().before(deadline), "no $what")
        sleep(2.milliseconds)
    }
}

@Test
fun aStopClosesConnectionsThatHaveSentNothingAtOnce() {
    withBroker {
        val silent = List(40) { dial("tcp", address) }
        until("40 connections") { broker.connectionCount == 40 }
        val started = now()
        shutdown()
        val took = since(started)
        assertTrue(took < 1.seconds, "stop took $took")
        for (c in silent) expectClosed(c)
        assertEquals(0, broker.connectionCount)
    }
}

@Test
fun aStopWhileClientsDialLeavesNoConnectionBehind() {
    repeat(20) { round ->
        withBroker {
            val dialled = Chan<Conn?>(50)
            repeat(50) {
                kotlin.go {
                    val c: Conn? = try {
                        dial("tcp", address)
                    } catch (e: GoError) {
                        null // refused: the listener is closed
                    }
                    dialled.send(c)
                }
            }
            if (round % 2 == 1) sleep(1.milliseconds)
            val started = now()
            shutdown()
            val took = since(started)
            assertTrue(took < 1.seconds, "round $round: stop took $took")
            assertEquals(0, broker.connectionCount)
            repeat(50) { dialled.receive()?.close() }
        }
    }
}

@Test
fun aConnectionThatComesAfterTheStopIsClosed() {
    withBroker {
        shutdown()
        val (server, client) = pipe()
        broker.accept(server) // returns at once, without reading
        expectClosed(client)
    }
}

/** Serves one connection whose [onRead] `read` or else `write` throws; the lines of the log after its end. */
private fun linesOfABrokenConnection(onRead: Boolean): List<String> {
    val log = Log()
    withBroker {
        broker.log = { log.add(it) }
        val (server, client) = pipe()
        val done = Chan<Unit>()
        kotlin.go {
            broker.accept(BrokenConn(server, onRead))
            done.close()
        }
        if (!onRead) client.write(connectPacket())
        done.receive()
        client.close()
    }
    return log.lines()
}

@Test
fun anExceptionWhileReadingIsOneLogLine() {
    val lines = linesOfABrokenConnection(onRead = true)
    assertEquals(1, lines.size, lines.toString())
    assertContains(lines[0], "connection of pipe failed: IllegalStateException: broken read at ")
    assertContains(lines[0], ".kt:")
    assertFalse(lines[0].contains("\n"), lines[0])
}

@Test
fun anExceptionWhileWritingIsOneLogLine() {
    val lines = linesOfABrokenConnection(onRead = false)
    assertEquals(1, lines.size, lines.toString())
    assertContains(lines[0], "writer of pipe failed: IllegalStateException: broken write at ")
}

@Test
fun theOrdinaryEndsOfAConnectionAreNotLogged() {
    val log = Log()
    withBroker {
        broker.log = { log.add(it) }

        // closed before and after CONNECT
        dial("tcp", address).close()
        val c = client("c1") { connect() }
        c.conn.close()

        // broken input: a reserved packet type, half a packet, a second CONNECT
        val garbage = dial("tcp", address)
        garbage.write(byteArrayOf(0, 0, 0, 0))
        expectClosed(garbage)
        val half = dial("tcp", address)
        half.write(byteArrayOf(0x10, 100, 1))
        half.close()
        val twice = dial("tcp", address)
        twice.write(connectPacket())
        twice.write(connectPacket())
        expectClosed(twice)

        // an unknown protocol level whose client is gone before the refusal can be written
        val (server, gone) = pipe()
        val done = Chan<Unit>()
        kotlin.go {
            broker.accept(server)
            done.close()
        }
        gone.write(connectPacket(level = 9))
        gone.close()
        done.receive()

        // a topic name that is none, and the stop of the broker with a client online
        client("c2") {
            connect()
            send(Publish("a/#", "x".encodeToByteArray(), Qos.AtMostOnce, false, false, null, null))
        }
        client("c3") { connect() }
        until("the end of c1 and c2") { broker.connectionCount == 1 }
        shutdown()
    }
    assertEquals(emptyList<String>(), log.lines())
}
