package natsgokt.testkit

import go.bufio.Reader
import go.bufio.newReader
import go.io.readFull
import go.net.Conn
import go.time.Duration
import go.time.now
import gokotlin.concurrent.seconds
import kotlin.test.*

@DslMarker
annotation class SessionDsl

/**
 * A scripted protocol session over one connection, for tests:
 *
 * ```kotlin
 * session(conn) {
 *     expectInfo()
 *     send("CONNECT {\"verbose\":true}"); expect("+OK")
 *     sub("foo", sid = 1); expect("+OK")
 *     pub("foo", "hi"); expect("+OK")
 *     expectMsg("foo", sid = 1, "hi")
 * }
 * ```
 *
 * Every read has a deadline ([timeout]), so a missing reply fails the test instead of hanging it. Nothing sleeps: a test that
 * needs the server to have handled what was sent uses [sync] (a `PING` / `PONG` round trip).
 */
@SessionDsl
class Session(val conn: Conn, private val timeout: Duration) {
    private val reader: Reader = newReader(conn)

    /** Sends [line] and `\r\n`. */
    fun send(line: String) = sendRaw(line + "\r\n")

    /** Sends [text] as it is (for ops split over writes). */
    fun sendRaw(text: String) {
        conn.write(text.encodeToByteArray())
    }

    /** The next line from the server, without `\r\n`. */
    fun readLine(): String {
        conn.setReadDeadline(now().add(timeout))
        val line = reader.readString(10u)
        assertTrue(line.endsWith("\r\n"), "line '$line' ends with CRLF")
        return line.removeSuffix("\r\n")
    }

    fun expect(line: String) = assertEquals(line, readLine())

    fun expectOk() = expect("+OK")

    fun expectErr(text: String) = expect("-ERR '$text'")

    /** The server's `INFO` line as its JSON text. */
    fun expectInfo(): String {
        val line = readLine()
        assertTrue(line.startsWith("INFO {"), "expected INFO, got '$line'")
        return line.removePrefix("INFO ")
    }

    fun connect(json: String = "{\"verbose\":false,\"pedantic\":false,\"headers\":true,\"protocol\":1}") = send("CONNECT $json")

    fun sub(subject: String, sid: Int, queue: String? = null) = send(if (queue == null) "SUB $subject $sid" else "SUB $subject $queue $sid")

    fun unsub(sid: Int, max: Int? = null) = send(if (max == null) "UNSUB $sid" else "UNSUB $sid $max")

    fun pub(subject: String, payload: String, reply: String? = null) {
        val head = if (reply == null) "PUB $subject" else "PUB $subject $reply"
        sendRaw("$head ${payload.length}\r\n$payload\r\n")
    }

    /** `HPUB` with the header lines [headers] (`"Name: value"`), the `NATS/1.0` block made here. */
    fun hpub(subject: String, headers: List<String>, payload: String, reply: String? = null) {
        val block = headerBlock(headers)
        val head = if (reply == null) "HPUB $subject" else "HPUB $subject $reply"
        sendRaw("$head ${block.length} ${block.length + payload.length}\r\n$block$payload\r\n")
    }

    /** `PING`, then everything up to the `PONG` must already have been read: the server has handled all that was sent. */
    fun sync() {
        send("PING")
        expect("PONG")
    }

    fun expectMsg(subject: String, sid: Int, payload: String, reply: String? = null) {
        val head = if (reply == null) "MSG $subject $sid ${payload.length}" else "MSG $subject $sid $reply ${payload.length}"
        expect(head)
        assertEquals(payload, readPayload(payload.length))
    }

    fun expectHMsg(subject: String, sid: Int, headers: List<String>, payload: String, reply: String? = null) {
        val block = headerBlock(headers)
        val sizes = "${block.length} ${block.length + payload.length}"
        expect(if (reply == null) "HMSG $subject $sid $sizes" else "HMSG $subject $sid $reply $sizes")
        assertEquals(block + payload, readPayload(block.length + payload.length))
    }

    /** `PING`, then every `MSG` that arrives before the `PONG`: what the server had queued for this client. */
    fun drain(): List<Received> {
        send("PING")
        return buildList {
            while (true) {
                val line = readLine()
                if (line == "PONG") break
                add(parseMsg(line))
            }
        }
    }

    /** The next `MSG` as (subject, sid, reply, payload), whatever it is. */
    fun nextMsg(): Received = parseMsg(readLine())

    private fun parseMsg(line: String): Received {
        val parts = line.split(" ")
        assertEquals("MSG", parts[0], "expected MSG, got '$line'")
        val size = parts.last().toInt()
        return Received(parts[1], parts[2], if (parts.size == 5) parts[3] else null, readPayload(size))
    }

    fun readPayload(size: Int): String {
        conn.setReadDeadline(now().add(timeout))
        val buf = ByteArray(size + 2)
        readFull(reader, buf)
        assertEquals("\r\n", buf.decodeToString(size, size + 2), "payload ends with CRLF")
        return buf.decodeToString(0, size)
    }

    /** The server closed the connection (after the lines read so far). */
    fun expectClosed() {
        // a pipe that the other end has closed already refuses the deadline: that is "closed" too
        val error = runCatching {
            conn.setReadDeadline(now().add(timeout))
            reader.readString(10u)
        }.exceptionOrNull()
        assertNotNull(error, "connection closed")
        assertFalse(error.message.orEmpty().contains("timeout"), "closed, not timed out: ${error.message}")
    }
}

data class Received(val subject: String, val sid: String, val reply: String?, val payload: String)

fun headerBlock(headers: List<String>): String = "NATS/1.0\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n"

/** Runs [block] as a [Session] on [conn] and closes the connection at the end. */
inline fun session(conn: Conn, timeout: Duration = 2.seconds, block: Session.() -> Unit) {
    try {
        Session(conn, timeout).block()
    } finally {
        conn.close()
    }
}
