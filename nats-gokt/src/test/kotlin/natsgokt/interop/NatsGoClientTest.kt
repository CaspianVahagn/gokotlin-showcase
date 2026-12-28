package natsgokt.interop

import go.bufio.newReader
import go.encoding.json.unmarshal
import go.errors.`is` as isError
import go.github.com.nats_io.nats.go.Conn
import go.github.com.nats_io.nats.go.Msg
import go.github.com.nats_io.nats.go.connect
import go.github.com.nats_io.nats.go.errNoResponders
import go.github.com.nats_io.nats.go.newMsg
import go.os.exec.command
import go.os.getenv
import go.os.interrupt
import go.os.stat
import go.os.stderr
import go.path.filepath.join
import go.testing.T
import go.time.now
import go.time.since
import gokotlin.GoTagNaming
import gokotlin.GoTags
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.seconds
import kotlin.test.*

// The official Go client, nats.go, against the nats-gokt binary: pub/sub, queue groups, request/reply, headers, no responders
// and the streams API. The binary is build/nats-gokt (scripts/build.sh) or NATS_GOKT_BIN, a -race build say; without it the
// tests are skipped. A race in such a server makes it exit 66, and so the test fail.
//   go build -race -o build/nats-gokt-race ./gen/cmd/natsgokt
//   NATS_GOKT_BIN=$PWD/build/nats-gokt-race gokt test -- -count=1 -race

/** Runs the binary with [args] on a free port and gives [test] its URL; then SIGINT, a graceful stop that must exit 0. */
inline fun withBroker(t: T, vararg args: String, test: (String) -> Unit) {
    // a test runs in the directory of its Go package, gen/natsgokt/interop
    val bin = getenv("NATS_GOKT_BIN").ifEmpty { "../../../build/nats-gokt" }
    if (runCatching { stat(bin) }.isFailure) t.skip("$bin is missing (scripts/build.sh)")
    val flags = listOf("-a", "127.0.0.1", "-p", "0") + args
    val cmd = command(bin, *flags.toTypedArray())
    cmd.stderr = stderr
    val out = cmd.stdoutPipe()
    cmd.start()
    try {
        val line = newReader(out).readString(10u)
        assertContains(line, " on ", message = "the listening line")
        test("nats://" + line.substringAfterLast(" on ").trim())
    } finally {
        cmd.process!!.signal(interrupt!!)
        cmd.wait()
    }
}

/** A nats.go connection to [url] for the duration of [test]. */
inline fun withConnection(url: String, test: (Conn) -> Unit) {
    val nc = connect(url)
    try {
        test(nc)
    } finally {
        nc.close()
    }
}

@Test
fun pubSub(t: T) {
    withBroker(t) { url ->
        withConnection(url) { nc ->
            val sub = nc.subscribeSync("orders.*")
            nc.publish("orders.new", "hello".encodeToByteArray())
            val msg = sub.nextMsg(2.seconds)
            assertEquals("orders.new", msg.subject)
            assertEquals("hello", msg.data.decodeToString())
        }
    }
}

@Test
fun queueGroup(t: T) {
    withBroker(t) { url ->
        val members = List(3) { connect(url) }
        try {
            val subs = members.map { nc ->
                val sub = nc.queueSubscribeSync("jobs", "workers")
                nc.flush()
                sub
            }
            val n = 60
            withConnection(url) { pub ->
                for (i in 0 until n) pub.publish("jobs", "job $i".encodeToByteArray())
                pub.flush()
            }
            val got = mutableListOf<String>()
            val deadline = now().add(5.seconds)
            while (got.size < n && now().before(deadline)) {
                for (sub in subs) sub.nextMsgResult(10.milliseconds).getOrNull()?.let { got.add(it.data.decodeToString()) }
            }
            assertEquals(n, got.size)
            assertEquals(n, got.toSet().size, "a message was delivered twice")
            for (sub in subs) assertTrue(sub.nextMsgResult(50.milliseconds).isFailure, "an extra message")
        } finally {
            for (nc in members) nc.close()
        }
    }
}

@Test
fun requestReply(t: T) {
    withBroker(t) { url ->
        withConnection(url) { service ->
            service.subscribe("greet") { m -> m.respond("hello ${m.data.decodeToString()}".encodeToByteArray()) }
            service.flush()
            withConnection(url) { client ->
                val reply = client.request("greet", "kotlin".encodeToByteArray(), 2.seconds)
                assertEquals("hello kotlin", reply.data.decodeToString())
            }
        }
    }
}

@Test
fun headersAndNoResponders(t: T) {
    withBroker(t) { url ->
        withConnection(url) { nc ->
            val sub = nc.subscribeSync("h")
            val msg = newMsg("h")
            msg.header.set("Trace-Id", "42")
            msg.data = "body".encodeToByteArray()
            nc.publishMsg(msg)
            val got = sub.nextMsg(2.seconds)
            assertEquals("42", got.header.get("Trace-Id"))
            assertEquals("body", got.data.decodeToString())
            // nats.go asks for no_responders: a request nobody serves fails at once, not after the timeout
            val startedAt = now()
            val error = assertFailsWith<GoError> { nc.request("nobody.home", null, 2.seconds) }
            assertTrue(isError(error, errNoResponders), "err = $error, want ErrNoResponders")
            assertTrue(since(startedAt) < 1.seconds, "no responders took ${since(startedAt)}")
        }
    }
}

/** The fields of the `$GS.*` replies that [streams] reads; -1: the reply had no such field. */
@GoTags("json", naming = GoTagNaming.SnakeCase)
class ApiReply(var error: String = "", var seq: Long = -1, var ackFloor: Long = -1, var inFlight: Int = -1)

/** A request of the streams API that must not be answered with an error. */
fun Conn.api(subject: String, body: String): ApiReply {
    val data = request(subject, body.encodeToByteArray(), 2.seconds).data
    val reply = ApiReply()
    unmarshal(data, reply)
    assertEquals("", reply.error, subject)
    return reply
}

fun Conn.pull(): Msg = request("\$GS.CONSUMER.NEXT.orders.billing", null, 2.seconds)

/**
 * The durable streams with plain request/reply: create a stream and a pull consumer, store messages (the reply is the PubAck
 * after the commit), pull, acknowledge, then check the consumer's position.
 */
@Test
fun streams(t: T) {
    withBroker(t, "--store", join(t.tempDir(), "streams.db")) { url ->
        withConnection(url) { nc ->
            nc.api("\$GS.STREAM.CREATE.orders", "{\"subjects\":[\"orders.>\"]}")
            nc.api("\$GS.CONSUMER.CREATE.orders.billing", "{\"ack_wait\":5000000000}")
            for (i in 1L..3L) assertEquals(i, nc.api("orders.new", "order").seq, "PubAck")
            repeat(3) {
                val msg = nc.pull()
                assertEquals("order", msg.data.decodeToString())
                assertTrue(msg.reply.startsWith("\$GS.ACK.orders.billing."), "reply ${msg.reply}")
                nc.request(msg.reply, "+ACK".encodeToByteArray(), 2.seconds) // an acknowledgement with a confirmation
            }
            val info = nc.api("\$GS.CONSUMER.INFO.orders.billing", "")
            assertEquals(3L, info.ackFloor)
            assertEquals(0, info.inFlight)
            // nothing left: a status message, which nats.go parses into the Status / Description headers
            val empty = nc.pull()
            assertEquals("404", empty.header.get("Status"))
            assertEquals("No Messages", empty.header.get("Description"))
            assertEquals(0, empty.data.size)
        }
    }
}
