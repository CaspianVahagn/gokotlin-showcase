package natsgokt.protocol

import go.net.Conn
import go.net.pipe
import natsgokt.subject.MatchCache
import natsgokt.subject.Sublist
import natsgokt.testkit.*
import kotlin.test.*

/**
 * The test DSL against a tiny in-memory broker of one connection: parser, encoder and trie over `net.Pipe`, without the
 * server. It answers PING, honours verbose and delivers PUB/HPUB to its own subscriptions.
 */
private fun loopback(conn: Conn) {
    val parser = Parser()
    val subs = Sublist<ByteArray>()
    val cache = MatchCache(subs)
    val out = ByteBuilder()
    val buf = ByteArray(64)
    var verbose = true
    out.appendInfo(ServerInfo(serverId = "LOOP", maxPayload = 1024))
    conn.write(out.bytes())
    try {
        while (true) {
            val n = conn.read(buf)
            parser.feed(buf, n)
            out.clear()
            while (true) {
                val op = parser.next() ?: break
                if (op is Connect) verbose = parseConnectInfo(op.json).verbose
                // nats-server acknowledges an op (verbose) before it delivers what the op published
                if (verbose && op !is Ping && op !is Pong && op !is ClientOk) out.append(OK_FRAME)
                when (op) {
                    is Sub -> subs.insert(op.subject.decodeToString(), op.queue?.decodeToString(), op.sid.copyOf())
                    is Pub -> for (sid in cache.match(op.subject).plain) out.appendMsg(op.subject, sid, op.reply, op.payload)
                    is HPub -> for (sid in cache.match(op.subject).plain) out.appendHMsg(op.subject, sid, op.reply, op.headerSize, op.payload)
                    Ping -> out.append(PONG_FRAME)
                    is Connect, is Unsub, Pong, ClientOk -> {}
                }
            }
            // net.Pipe has no buffer: even an empty write waits for the reader, so write only what there is
            if (out.length > 0) conn.write(out.bytes())
        }
    } catch (e: ProtocolException) {
        e.reply?.let { out.clear(); out.appendErr(it); conn.write(out.bytes()) }
        conn.close()
    } catch (e: GoError) {
        conn.close()
    }
}

@Test
fun sessionDslOverAPipe() {
    val (client, server) = pipe()
    go { loopback(server) }
    session(client) {
        assertTrue(expectInfo().contains("\"server_id\":\"LOOP\""))
        send("CONNECT {\"verbose\":true}")
        expectOk()
        sub("foo.*", sid = 1)
        expectOk()
        pub("foo.bar", "hi", reply = "r")
        expect("+OK")
        expectMsg("foo.bar", sid = 1, "hi", reply = "r")
        hpub("foo.x", listOf("A: 1"), "body")
        expectOk()
        expectHMsg("foo.x", sid = 1, listOf("A: 1"), "body")
        sync()
        sendRaw("PU")
        sendRaw("B foo.y 3\r\nab")
        sendRaw("c\r\n")
        expectOk()
        assertEquals(Received("foo.y", "1", null, "abc"), nextMsg())
        send("BOGUS")
        expectErr(UNKNOWN_OPERATION)
        expectClosed()
    }
}
