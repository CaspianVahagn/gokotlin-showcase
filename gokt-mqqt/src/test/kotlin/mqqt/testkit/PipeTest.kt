package mqqt.testkit

import go.bufio.newReader
import go.net.Conn
import go.net.pipe
import gokotlin.concurrent.group
import mqqt.codec.ConnAck
import mqqt.codec.Connect
import mqqt.codec.Disconnect
import mqqt.codec.PacketReader
import mqqt.codec.PingReq
import mqqt.codec.PingResp
import mqqt.codec.ProtocolVersion
import mqqt.codec.PubAck
import mqqt.codec.PubComp
import mqqt.codec.PubRec
import mqqt.codec.PubRel
import mqqt.codec.Publish
import mqqt.codec.ReasonCode
import mqqt.codec.SubAck
import mqqt.codec.Subscribe
import mqqt.codec.writePacket
import kotlin.test.*

/**
 * A scripted peer at the other end of an in-memory pipe: an echo "broker" that answers CONNECT, SUBSCRIBE, PINGREQ and
 * the QoS flows, and sends every PUBLISH back. Enough to drive the test DSL without a broker.
 */
private fun echoPeer(conn: Conn) {
    val r = PacketReader(newReader(conn))
    val out = ByteBuilder(128)
    var version = ProtocolVersion.V311
    fun reply(p: mqqt.codec.Packet) {
        out.clear()
        out.writePacket(p, version)
        conn.write(out.bytes())
    }
    while (true) {
        when (val p = r.read()) {
            is Connect -> {
                version = p.version
                r.version = version
                reply(ConnAck(false, ReasonCode.Success))
            }
            is Subscribe -> reply(SubAck(p.packetId, p.subscriptions.map { ReasonCode.granted(it.qos) }))
            is Publish -> {
                p.packetId?.let { id -> reply(if (p.qos.code == 1) PubAck(id) else PubRec(id)) }
                reply(p)
            }
            is PubRel -> reply(PubComp(p.packetId))
            is PingReq -> reply(PingResp)
            is Disconnect -> {
                conn.close()
                return
            }
            else -> {}
        }
    }
}

@Test
fun testDslOverAPipe() {
    val (mine, theirs) = pipe()
    group {
        go { echoPeer(theirs) }
        go {
            TestClient(mine, "c1").apply {
                connect(clean = true)
                subscribe("a/+", qos = 1)
                expectSubAck(1)
                val id = publish("a/b", "hi", qos = 1)
                expectPubAck(id)
                expectPublish("a/b", "hi", qos = 1)
                val id2 = publish("a/c", "two", qos = 2)
                expectPubRec(id2)
                expectPublish("a/c", "two", qos = 2)
                pubrel(id2!!)
                expectPubComp(id2)
                ping()
                expectNothing()
                disconnect()
                expectClosed()
            }
        }
    }
}

@Test
fun expectationsFailWithAMessage() {
    val (mine, theirs) = pipe()
    group {
        go { echoPeer(theirs) }
        go {
            val c = TestClient(mine, "c2", ProtocolVersion.V5)
            c.connect()
            c.publish("x", "y")
            val e = assertFailsWith<AssertionError> { c.expect<SubAck>() }
            assertTrue(e.message!!.contains("c2: expected SubAck, got PUBLISH(x"), e.message)
            c.disconnect()
            c.expectClosed()
        }
    }
}
