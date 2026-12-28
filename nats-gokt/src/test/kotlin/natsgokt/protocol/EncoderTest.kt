package natsgokt.protocol

import kotlin.test.*

private fun frame(block: ByteBuilder.() -> Unit): String = ByteBuilder().apply(block).bytes().decodeToString()

@Test
fun msgFrames() {
    val subject = "foo.bar".encodeToByteArray()
    val sid = "7".encodeToByteArray()
    assertEquals("MSG foo.bar 7 5\r\nhello\r\n", frame { appendMsg(subject, sid, null, "hello".encodeToByteArray()) })
    assertEquals("MSG foo.bar 7 _INBOX.1 0\r\n\r\n", frame { appendMsg(subject, sid, "_INBOX.1".encodeToByteArray(), NO_BYTES) })
    val hp = "NATS/1.0\r\n\r\nhi".encodeToByteArray()
    assertEquals("HMSG foo.bar 7 12 14\r\nNATS/1.0\r\n\r\nhi\r\n", frame { appendHMsg(subject, sid, null, 12, hp) })
    assertEquals("HMSG foo.bar 7 r 12 14\r\nNATS/1.0\r\n\r\nhi\r\n", frame { appendHMsg(subject, sid, "r".encodeToByteArray(), 12, hp) })
}

@Test
fun decimals() {
    for (n in listOf(0, 1, 9, 10, 99, 100, 1234567, 1048576, Int.MAX_VALUE)) assertEquals(n.toString(), frame { appendDecimal(n) })
}

@Test
fun errAndControlFrames() {
    assertEquals("-ERR 'Unknown Protocol Operation'\r\n", frame { appendErr(UNKNOWN_OPERATION) })
    assertEquals("+OK\r\nPING\r\nPONG\r\n", frame { append(OK_FRAME); append(PING_FRAME); append(PONG_FRAME) })
}

@Test
fun infoJsonUsesNatsFieldNames() {
    val text = frame { appendInfo(ServerInfo(serverId = "S1", version = "0.1.0", host = "127.0.0.1", port = 4222, maxPayload = 1024, clientId = 3)) }
    assertEquals(
        "INFO {\"server_id\":\"S1\",\"server_name\":\"\",\"version\":\"0.1.0\",\"proto\":1,\"go\":\"\",\"host\":\"127.0.0.1\",\"port\":4222," +
            "\"headers\":true,\"max_payload\":1024,\"client_id\":3}\r\n",
        text,
    )
}

@Test
fun connectDefaultsAreNatsServers() {
    val info = parseConnectInfo("{}".encodeToByteArray())
    assertTrue(info.verbose)
    assertTrue(info.pedantic)
    assertTrue(info.echo)
    assertFalse(info.headers)
    val full = parseConnectInfo("{\"verbose\":false,\"headers\":true,\"no_responders\":true,\"user\":\"a\",\"pass\":\"b\",\"auth_token\":\"t\",\"protocol\":1}".encodeToByteArray())
    assertFalse(full.verbose)
    assertTrue(full.noResponders)
    assertEquals("a", full.user)
    assertEquals("t", full.authToken)
    assertEquals(1, full.protocol)
    assertNull(assertFailsWith<ProtocolException> { parseConnectInfo("{bad".encodeToByteArray()) }.reply)
}
