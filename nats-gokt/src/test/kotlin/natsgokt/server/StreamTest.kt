package natsgokt.server

import go.testing.T
import gokotlin.concurrent.milliseconds
import natsgokt.config.*
import natsgokt.stream.subjectsCollide
import natsgokt.testkit.*
import gokotlin.testing.subtest
import kotlin.test.*

private fun ServerOptionsBuilder.orders(path: String, block: StreamBuilder.() -> Unit = {}) {
    store(sqlite(path)) {
        stream("orders") {
            subjects("orders.>")
            consumer("pull")
            block()
        }
    }
}

/** An API request on [subject]; the JSON answer. */
private fun Session.api(subject: String, body: String = ""): String {
    sub("_INBOX.api", sid = 99)
    pub(subject, body, reply = "_INBOX.api")
    val answer = nextMsg().payload
    unsub(99)
    return answer
}

/** Publishes with a reply subject and waits for the PubAck. */
private fun Session.store(subject: String, payload: String): String {
    pub(subject, payload, reply = "_INBOX.ack")
    return nextMsg().payload
}

private fun Session.pull(consumer: String, batch: Int): List<Received> {
    pub("\$GS.CONSUMER.NEXT.orders.$consumer", "{\"batch\":$batch}", reply = "_INBOX.pull")
    return drain()
}

@Test
fun captureAndPullWithAck(t: T) = withServer({ orders(t.tempDir() + "/s.db") }) { server ->
    clientSession(server) {
        sub("_INBOX.ack", sid = 1)
        sub("_INBOX.pull", sid = 2)
        assertEquals((1..3).map { "{\"stream\":\"orders\",\"seq\":$it}" }, (1..3).map { store("orders.new", "o$it") })
        val got = pull("pull", 2)
        assertEquals(listOf("o1", "o2"), got.map { it.payload })
        assertEquals(listOf("\$GS.ACK.orders.pull.1.1", "\$GS.ACK.orders.pull.2.1"), got.map { it.reply })
        pub(got[0].reply!!, "+ACK")
        val info = api("\$GS.CONSUMER.INFO.orders.pull")
        assertTrue(info.contains("\"ack_floor\":1") && info.contains("\"in_flight\":1") && info.contains("\"next_seq\":3"), info)
        assertTrue(api("\$GS.STREAM.INFO.orders").contains("\"messages\":3"))
    }
}

@Test
fun retentionByCountAndBytes(t: T) = withServer({
    store(sqlite(t.tempDir() + "/r.db")) {
        stream("count") { subjects("count.>"); maxMsgs = 3 }
        stream("size") { subjects("size.>"); maxBytes = 10.bytes }
    }
}) { server ->
    clientSession(server) {
        sub("_INBOX.ack", sid = 1)
        repeat(5) { store("count.x", "m$it") }
        repeat(5) { store("size.x", "abcd") }
        val count = api("\$GS.STREAM.INFO.count")
        assertTrue(count.contains("\"messages\":3") && count.contains("\"first_seq\":3") && count.contains("\"last_seq\":5"), count)
        val size = api("\$GS.STREAM.INFO.size")
        assertTrue(size.contains("\"messages\":2") && size.contains("\"bytes\":8") && size.contains("\"first_seq\":4"), size)
    }
}

@Test
fun pullSkipsWhatRetentionRemovedAndKeepsTheOrderAroundGaps(t: T) = withServer({
    orders(t.tempDir() + "/g.db") { maxMsgs = 3 }
}) { server ->
    clientSession(server) {
        sub("_INBOX.ack", sid = 1)
        sub("_INBOX.pull", sid = 2)
        repeat(5) { store("orders.x", "m${it + 1}") }
        val got = pull("pull", 10)
        assertEquals(listOf("m3", "m4", "m5"), got.map { it.payload })
        assertTrue(api("\$GS.CONSUMER.INFO.orders.pull").contains("\"ack_floor\":2"), "messages 1 and 2 count as acknowledged")
        // 4 is acknowledged, 3 and 5 are nak'ed: one pull redelivers two sequences that are not neighbours
        pub(got[1].reply!!, "+ACK")
        pub(got[0].reply!!, "-NAK")
        pub(got[2].reply!!, "-NAK")
        assertEquals(listOf("m3", "m5"), pull("pull", 10).map { it.payload })
    }
}

@Test
fun pushConsumerDeliversAsMessagesArrive(t: T) = withServer({ orders(t.tempDir() + "/p.db") { consumer("push") { deliverTo("push.orders") } } }) { server ->
    clientSession(server) {
        sub("push.orders", sid = 5)
        sync()
        clientSession(server) { pub("orders.eu", "first"); sync() }
        val m = nextMsg()
        assertEquals(Received("push.orders", "5", "\$GS.ACK.orders.push.1.1", "first"), m)
        pub(m.reply!!, "")
        sync()
    }
}

@Test
fun nakTermAckWaitAndMaxDeliver(t: T) = withServer({
    orders(t.tempDir() + "/n.db") { consumer("slow") { ackWait = 100.milliseconds; maxDeliver = 2 } }
}) { server ->
    clientSession(server) {
        sub("_INBOX.ack", sid = 1)
        sub("_INBOX.pull", sid = 2)
        repeat(3) { store("orders.x", "m${it + 1}") }
        // nak: the same message again at once, delivery 2
        val first = pull("pull", 1).single()
        pub(first.reply!!, "-NAK")
        assertEquals("\$GS.ACK.orders.pull.1.2", pull("pull", 1).single().reply)
        // term: never again
        pub("\$GS.ACK.orders.pull.1.2", "+TERM")
        assertEquals(listOf("m2"), pull("pull", 1).map { it.payload })
        // ack wait 100 ms, max deliver 2: delivered twice, then given up
        assertEquals("\$GS.ACK.orders.slow.1.1", pull("slow", 1).single().reply)
        go.time.sleep(150.milliseconds)
        val again = pull("slow", 1)
        assertEquals("\$GS.ACK.orders.slow.1.2", again.first().reply)
        go.time.sleep(150.milliseconds)
        assertEquals(listOf("m2", "m3"), pull("slow", 2).map { it.payload }, "message 1 was given up after 2 deliveries")
    }
}

@Test
fun emptyPullIsANoMessagesStatus(t: T) = withServer({ orders(t.tempDir() + "/e.db") }) { server ->
    clientSession(server) {
        sub("_INBOX.pull", sid = 2)
        pub("\$GS.CONSUMER.NEXT.orders.pull", "", reply = "_INBOX.pull")
        expect("HMSG _INBOX.pull 2 28 28")
        assertEquals("NATS/1.0 404 No Messages\r\n\r\n", readPayload(28))
    }
}

@Test
fun restartKeepsMessagesAndRedeliversUnacked(t: T) {
    val path = t.tempDir() + "/restart.db"
    withServer({ orders(path) }) { server ->
        clientSession(server) {
            sub("_INBOX.ack", sid = 1)
            sub("_INBOX.pull", sid = 2)
            repeat(3) { store("orders.x", "m${it + 1}") }
            val got = pull("pull", 2)
            pub(got[0].reply!!, "+ACK")
            sync()
        }
    }
    withServer({ orders(path) }) { server ->
        clientSession(server) {
            sub("_INBOX.pull", sid = 2)
            assertTrue(api("\$GS.STREAM.INFO.orders").contains("\"last_seq\":3"))
            val got = pull("pull", 5)
            assertEquals(listOf("m2", "m3"), got.map { it.payload })
            assertEquals("\$GS.ACK.orders.pull.2.2", got[0].reply, "seq 2 was in flight before the restart: delivery 2")
        }
    }
}

@Test
fun concurrentPublishersGetUniqueSequences(t: T) = withServer({ orders(t.tempDir() + "/c.db") }) { server ->
    val publishers = List(4) { openClient(server) }
    try {
        for ((i, p) in publishers.withIndex()) p.sub("_INBOX.ack$i", sid = 1)
        for ((i, p) in publishers.withIndex()) repeat(250) { p.pub("orders.load", "p$i-$it", reply = "_INBOX.ack$i") }
        val seqs = publishers.flatMap { p -> List(250) { p.nextMsg().payload.substringAfter("\"seq\":").removeSuffix("}").toLong() } }
        assertEquals((1L..1000L).toList(), seqs.sorted())
    } finally {
        publishers.forEach { it.conn.close() }
    }
}

@Test
fun managementApi(t: T) = withServer({ store(sqlite(t.tempDir() + "/a.db")) {} }) { server ->
    clientSession(server) {
        val created = api("\$GS.STREAM.CREATE.events", "{\"subjects\":[\"events.*\"],\"max_msgs\":100}")
        assertTrue(created.contains("\"name\":\"events\"") && created.contains("\"max_msgs\":100"), created)
        // encoding/json escapes '>' (HTML-safe), as nats-server's JSON does
        assertEquals("{\"error\":\"subject 'events.\\u003e' overlaps 'events.*' of stream 'events'\"}", api("\$GS.STREAM.CREATE.more", "{\"subjects\":[\"events.>\"]}"))
        assertEquals("{\"error\":\"stream 'bad' needs subjects\"}", api("\$GS.STREAM.CREATE.bad", "{}"))
        val consumer = api("\$GS.CONSUMER.CREATE.events.audit", "{\"start\":\"new\",\"max_deliver\":3}")
        assertTrue(consumer.contains("\"max_deliver\":3") && consumer.contains("\"start\":\"new\""), consumer)
        assertEquals("{\"error\":\"no stream 'nope'\"}", api("\$GS.STREAM.INFO.nope"))
        assertEquals("{\"deleted\":true}", api("\$GS.CONSUMER.DELETE.events.audit"))
        assertEquals("{\"deleted\":true}", api("\$GS.STREAM.DELETE.events"))
        assertEquals("{\"error\":\"no stream 'events'\"}", api("\$GS.STREAM.INFO.events"))
    }
}

@Test
fun subjectCollisions(t: T) {
    data class Case(val a: String, val b: String, val collide: Boolean)
    for (c in listOf(
        Case("a.b", "a.b", true), Case("a.*", "a.b", true), Case("a.>", "a.b.c", true), Case("a.*", "a.b.c", false),
        Case("a.b", "a.c", false), Case("*.b", "a.*", true), Case(">", "x", true), Case("a", "a.b", false),
    )) t.subtest("${c.a} ${c.b}") { assertEquals(c.collide, subjectsCollide(c.a, c.b)) }
}
