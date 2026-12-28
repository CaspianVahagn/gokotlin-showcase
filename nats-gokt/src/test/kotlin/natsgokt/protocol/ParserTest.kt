package natsgokt.protocol

import kotlin.test.*

/** One line per op, made at once: the op's fields are views that the next `next()` may reuse. */
private fun describe(op: ClientOp): String = when (op) {
    is Connect -> "CONNECT ${op.json.decodeToString()}"
    is Pub -> "PUB ${op.subject.decodeToString()} ${op.reply?.decodeToString() ?: "-"} [${op.payload.decodeToString()}]"
    is HPub -> "HPUB ${op.subject.decodeToString()} ${op.reply?.decodeToString() ?: "-"} ${op.headerSize} [${op.payload.decodeToString()}]"
    is Sub -> "SUB ${op.subject.decodeToString()} ${op.queue?.decodeToString() ?: "-"} ${op.sid.decodeToString()}"
    is Unsub -> "UNSUB ${op.sid.decodeToString()} ${op.max ?: "-"}"
    Ping -> "PING"
    Pong -> "PONG"
    ClientOk -> "+OK"
}

/** Feeds [chunks] one by one and describes every op that comes out. */
private fun parseChunks(chunks: List<ByteArray>, parser: Parser = Parser()): List<String> = buildList {
    for (chunk in chunks) {
        parser.feed(chunk)
        while (true) add(describe(parser.next() ?: break))
    }
}

private fun parseAll(text: String, parser: Parser = Parser()) = parseChunks(listOf(text.encodeToByteArray()), parser)

private val STREAM = "CONNECT {\"verbose\":false}\r\n" +
    "PUB foo 5\r\nhello\r\n" +
    "pub foo.bar  reply.1\t3\r\nabc\r\n" +
    "HPUB h 12 14\r\nNATS/1.0\r\n\r\nhi\r\n" +
    "HPUB h r 12 12\r\nNATS/1.0\r\n\r\n\r\n" +
    "SUB foo 1\r\n" +
    "sub foo.* workers 22\r\n" +
    "UNSUB 1\r\n" +
    "UNSUB 22 5\r\n" +
    "PUB empty 0\r\n\r\n" +
    "PING\r\nPONG\r\n+OK\r\n" +
    "PUB bare 2\nab\r\n"

private val EXPECTED = listOf(
    "CONNECT {\"verbose\":false}",
    "PUB foo - [hello]",
    "PUB foo.bar reply.1 [abc]",
    "HPUB h - 12 [NATS/1.0\r\n\r\nhi]",
    "HPUB h r 12 [NATS/1.0\r\n\r\n]",
    "SUB foo - 1",
    "SUB foo.* workers 22",
    "UNSUB 1 -",
    "UNSUB 22 5",
    "PUB empty - []",
    "PING",
    "PONG",
    "+OK",
    "PUB bare - [ab]",
)

@Test
fun parsesEveryOp() {
    assertEquals(EXPECTED, parseAll(STREAM))
}

@Test
fun splitAtEveryBytePosition() {
    val bytes = STREAM.encodeToByteArray()
    for (cut in 1 until bytes.size) {
        val chunks = listOf(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))
        assertEquals(EXPECTED, parseChunks(chunks), "split at byte $cut")
    }
}

@Test
fun oneByteAtATime() {
    val bytes = STREAM.encodeToByteArray()
    assertEquals(EXPECTED, parseChunks(List(bytes.size) { bytes.copyOfRange(it, it + 1) }))
}

@Test
fun threeWaySplitsReuseOneBuffer() {
    // the server reads into one buffer: an op that spans reads must survive the buffer being overwritten
    val bytes = STREAM.encodeToByteArray()
    val parser = Parser()
    val buf = ByteArray(7)
    val seen = mutableListOf<String>()
    var at = 0
    while (at < bytes.size) {
        val n = minOf(buf.size, bytes.size - at)
        bytes.copyInto(buf, 0, at, at + n)
        buf.fill(0, n, buf.size)
        parser.feed(buf, n)
        while (true) seen.add(describe(parser.next() ?: break))
        buf.fill('#'.code.toByte())
        at += n
    }
    assertEquals(EXPECTED, seen)
}

private fun violation(text: String, parser: Parser = Parser()): ProtocolException =
    assertFailsWith<ProtocolException> { parseAll(text, parser) }

@Test
fun unknownOps() {
    for (bad in listOf("FOO bar\r\n", "\r\n", "PUBX foo 1\r\n", "MSG foo 1 1\r\n", "PIN\r\n", "CONNEC{}\r\n", "PUB\r\n", "SUB\r\n", "UNSUB\r\n")) {
        assertEquals(UNKNOWN_OPERATION, violation(bad).reply, bad)
    }
}

@Test
fun anOpNameMayBeGluedToWhatFollowsItAsForNatsServer() {
    assertEquals(listOf("CONNECT {}", "CONNECT {\"name\":\"a b\"}", "+OK", "PING"), parseAll("CONNECT{}\r\nconnect{\"name\":\"a b\"}\r\nINFO{\"port\":1}\r\nPING\r\n"))
    assertEquals(listOf("PING", "PING", "PONG", "+OK"), parseAll("PINGX\r\npingfoo bar\r\nPONG{}\r\n+OKX\r\n"))
    assertNull(violation("INFOx\r\n").reply)
    for (bad in listOf("PUBfoo 0\r\n\r\n", "HPUBfoo 12 12\r\n", "SUBfoo 1\r\n", "UNSUB1\r\n", "-ERRx\r\n")) {
        assertEquals(UNKNOWN_OPERATION, violation(bad).reply, bad)
    }
}

@Test
fun argumentCountsCloseWithoutErr() {
    for (bad in listOf("PUB foo\r\n", "PUB a b c 1\r\n", "PUB foo x\r\n", "SUB foo\r\n", "SUB a b c d\r\n", "UNSUB 1 2 3\r\n", "HPUB foo 5 3\r\n", "HPUB foo 1\r\n", "-ERR 'x'\r\n")) {
        assertNull(violation(bad).reply, bad)
    }
}

@Test
fun infoOfAClientIsIgnoredWhenItIsJson() {
    assertEquals(listOf("+OK", "PING"), parseAll("INFO {\"port\":1}\r\nPING\r\n"))
    for (bad in listOf("INFO\r\n", "INFO \r\n", "info x y z\r\n", "INFO [1]\r\n")) assertNull(violation(bad).reply, bad)
}

@Test
fun connectWithoutArgumentClosesWithoutErr() {
    val parser = Parser()
    parser.feed("CONNECT\r\n".encodeToByteArray())
    val connect = parser.next() as Connect
    assertEquals(0, connect.json.size)
    assertNull(assertFailsWith<ProtocolException> { parseConnectInfo(connect.json) }.reply)
}

@Test
fun beforeConnectTheFirstByteDecides() {
    for (bad in listOf("P", "PUB orders.x 1\r\n", "SUB", "INFO {}\r\n", "\r\n", "PUB a 2000000\r\n")) {
        assertEquals(AUTHORIZATION_VIOLATION, violation(bad, Parser().also { it.expectConnect = true }).reply, bad)
    }
    assertEquals(emptyList(), parseAll("C", Parser().also { it.expectConnect = true }))
}

@Test
fun hpubWithoutHeaderSupportIsRefusedAtItsLine() {
    assertNull(violation("HPUB a 12 12\r\n", Parser().also { it.acceptsHeaders = false }).reply)
}

@Test
fun payloadMustEndWithCrlf() {
    assertEquals(UNKNOWN_OPERATION, violation("PUB foo 2\r\nabc\r\n").reply)
    // also when the payload arrives in pieces
    val parser = Parser()
    parser.feed("PUB foo 2\r\na".encodeToByteArray())
    assertNull(parser.next())
    parser.feed("bxy".encodeToByteArray())
    assertEquals(UNKNOWN_OPERATION, assertFailsWith<ProtocolException> { parser.next() }.reply)
}

@Test
fun maxPayload() {
    val parser = Parser(maxPayload = 10)
    assertEquals(listOf("PUB a - [0123456789]"), parseAll("PUB a 10\r\n0123456789\r\n", parser))
    assertEquals(MAX_PAYLOAD_VIOLATION, violation("PUB a 11\r\n", parser).reply)
    assertEquals(MAX_PAYLOAD_VIOLATION, violation("HPUB a 2 11\r\n", Parser(maxPayload = 10)).reply)
}

@Test
fun maxControlLine() {
    val long = "x".repeat(40)
    assertEquals(listOf("SUB ${"y".repeat(20)} - 1"), parseAll("SUB ${"y".repeat(20)} 1\r\n", Parser(maxControlLine = 32)))
    assertEquals(MAX_CONTROL_LINE_EXCEEDED, violation("SUB $long 1\r\n", Parser(maxControlLine = 32)).reply)
    // a line without its end yet is checked as it grows
    val parser = Parser(maxControlLine = 32)
    parser.feed("PUB $long".encodeToByteArray())
    assertEquals(MAX_CONTROL_LINE_EXCEEDED, assertFailsWith<ProtocolException> { parser.next() }.reply)
    // CONNECT may be longer (credentials), up to MAX_CONNECT_LINE
    assertEquals(1, parseAll("CONNECT {\"name\":\"$long\"}\r\n", Parser(maxControlLine = 32)).size)
}

@Test
fun unsubMaxThatIsNoNumberIsAbsent() {
    assertEquals(listOf("UNSUB 1 -"), parseAll("UNSUB 1 x\r\n"))
}

@Test
fun pingWithTrailingBlanks() {
    assertEquals(listOf("PING", "PONG"), parseAll("PING  \r\npong\t\r\n"))
}

@Test
fun aLongPayloadSplitInMany() {
    val payload = "p".repeat(10_000)
    val bytes = "PUB big 10000\r\n$payload\r\nPING\r\n".encodeToByteArray()
    val chunks = bytes.toList().chunked(997).map { it.toByteArray() }
    assertEquals(listOf("PUB big - [$payload]", "PING"), parseChunks(chunks))
}

@Test
fun parsingPubsAllocatesNothing() {
    // the hot path: 100 PUB / HPUB per read, ops are reused views of the read buffer
    val one = "PUB orders.new _INBOX.x.1 5\r\nhello\r\nHPUB h 12 14\r\nNATS/1.0\r\n\r\nhi\r\nPING\r\n"
    val bytes = one.repeat(100).encodeToByteArray()
    val parser = Parser()
    var ops = 0
    val allocs = go.testing.allocsPerRun(50) {
        parser.feed(bytes)
        while (true) {
            parser.next() ?: break
            ops++
        }
    }
    assertEquals(0.0, allocs, "allocations per 300 ops")
    assertEquals(51 * 300, ops)
}

@Test
fun encodingMsgsAllocatesNothingOnceTheBufferGrew() {
    val subject = "orders.new".encodeToByteArray()
    val sid = "12".encodeToByteArray()
    val payload = ByteArray(128)
    val out = ByteBuilder(64 * 1024)
    val allocs = go.testing.allocsPerRun(50) {
        out.clear()
        repeat(100) { out.appendMsg(subject, sid, null, payload) }
    }
    assertEquals(0.0, allocs)
}
