package natsgokt.server

import natsgokt.config.*
import natsgokt.protocol.MAX_PAYLOAD_VIOLATION
import natsgokt.protocol.UNKNOWN_OPERATION
import natsgokt.testkit.*
import kotlin.test.*

@Test
fun infoConnectPingAndAsyncInfo() = withServer({ serverName = "t1" }) { server ->
    session(connectTo(server)) {
        val info = expectInfo()
        for (field in listOf("\"server_name\":\"t1\"", "\"proto\":1", "\"headers\":true", "\"max_payload\":1048576", "\"client_id\":1")) {
            assertTrue(info.contains(field), "$field in $info")
        }
        send("CONNECT {\"protocol\":1}")
        expectOk()
        send("PING")
        expect("PONG")
        assertTrue(expectInfo().contains("\"connect_info\":true"))
        sync()
    }
}

@Test
fun pubSubAcrossConnectionsWithReply() = withServer { server ->
    clientSession(server) {
        sub("foo.*", sid = 1)
        sync()
        clientSession(server) {
            pub("foo.bar", "hello")
            pub("foo.baz", "", reply = "_INBOX.1")
            sync()
        }
        expectMsg("foo.bar", sid = 1, "hello")
        expectMsg("foo.baz", sid = 1, "", reply = "_INBOX.1")
    }
}

@Test
fun wildcardOrderIsNatsServers() = withServer { server ->
    clientSession(server) {
        for ((i, subject) in listOf("foo.*", "foo.>", "foo.bar", ">", "*.bar.*").withIndex()) sub(subject, sid = i + 1)
        pub("foo.bar", "x")
        assertEquals(listOf("4", "2", "3", "1"), drain().map { it.sid })
    }
}

@Test
fun queueGroupDeliversEachMessageOnce() = withServer { server ->
    val members = List(3) { openClient(server) }
    try {
        for (m in members) {
            m.sub("work", sid = 9, queue = "workers")
            m.sync()
        }
        clientSession(server) {
            sub("work", sid = 1)
            repeat(30) { pub("work", "job$it") }
            assertEquals(30, drain().size, "a plain subscription next to the group gets every message")
        }
        val got = members.flatMap { it.drain() }
        assertEquals((0 until 30).map { "job$it" }.sorted(), got.map { it.payload }.sorted())
        assertTrue(got.all { it.sid == "9" })
    } finally {
        members.forEach { it.conn.close() }
    }
}

@Test
fun unsubscribeAfterMaxMessages() = withServer { server ->
    clientSession(server) {
        sub("foo", sid = 1)
        unsub(1, max = 2)
        unsub(99)
        repeat(3) { pub("foo", "$it") }
        assertEquals(listOf("0", "1"), drain().map { it.payload })
        pub("foo", "3")
        assertEquals(emptyList(), drain())
        assertEquals(0L, server.server.sublist.count)
    }
}

@Test
fun echoOffSkipsOwnSubscriptions() = withServer { server ->
    clientSession(server, "{\"verbose\":false,\"pedantic\":false,\"echo\":false}") {
        sub("foo", sid = 1)
        pub("foo", "mine")
        assertEquals(emptyList(), drain())
    }
}

@Test
fun headersAndClientsWithoutThem() = withServer { server ->
    clientSession(server) {
        sub("h", sid = 1)
        clientSession(server, "{\"verbose\":false,\"pedantic\":false,\"headers\":false}") {
            sub("h", sid = 2)
            sync()
            clientSession(server) {
                hpub("h", listOf("Trace: 1"), "body")
                sync()
            }
            expectMsg("h", sid = 2, "body")
        }
        expectHMsg("h", sid = 1, listOf("Trace: 1"), "body")
    }
}

@Test
fun anHpubWithoutAHeaderBlockGoesOutAsMsg() = withServer { server ->
    clientSession(server) {
        sub("h", sid = 1)
        send("HPUB h 0 5")
        send("hello")
        expectMsg("h", sid = 1, "hello")
    }
}

@Test
fun anInfoOfTheClientIsIgnored() = withServer { server ->
    clientSession(server) {
        send("INFO {}")
        sync()
    }
}

@Test
fun connectWithoutArgumentIsClosedSilently() = withServer { server ->
    clientSession(server, null) {
        send("CONNECT")
        expectClosed()
    }
}

@Test
fun hpubWithoutHeaderSupportDoesNotWaitForThePayload() = withServer { server ->
    clientSession(server, "{\"verbose\":false,\"headers\":false}") {
        send("HPUB h 12 12")
        expectClosed()
    }
}

@Test
fun noRespondersStatus() = withServer { server ->
    clientSession(server, "{\"verbose\":false,\"pedantic\":false,\"headers\":true,\"no_responders\":true}") {
        sub("_INBOX.x", sid = 1)
        pub("nobody", "", reply = "_INBOX.x")
        expect("HMSG _INBOX.x 1 38 38")
        assertEquals("NATS/1.0 503\r\nNats-Subject: nobody\r\n\r\n", readPayload(38))
    }
}

@Test
fun requestReply() = withServer { server ->
    val service = openClient(server)
    val requester = openClient(server)
    try {
        service.sub("service", sid = 1)
        service.sync()
        requester.sub("_INBOX.abc.*", sid = 1)
        requester.pub("service", "req", reply = "_INBOX.abc.1")
        requester.sync()
        val request = service.nextMsg()
        assertEquals(Received("service", "1", "_INBOX.abc.1", "req"), request)
        service.pub(request.reply!!, "rep")
        service.sync()
        requester.expectMsg("_INBOX.abc.1", sid = 1, "rep")
    } finally {
        service.conn.close()
        requester.conn.close()
    }
}

@Test
fun verboseAndPedantic() = withServer { server ->
    clientSession(server, "{}") {
        expectOk()
        sub("foo", sid = 1)
        expectOk()
        pub("foo.*", "x")
        expectErr("Invalid Publish Subject")
        expectOk()
        send("SUB foo..bar 2")
        expectErr("Invalid Subject")
        pub("foo", "y")
        expectOk()
        expectMsg("foo", sid = 1, "y")
    }
}

@Test
fun protocolErrorsClose() = withServer({ limits { maxPayload = 16.bytes } }) { server ->
    clientSession(server) {
        send("FOO bar")
        expectErr(UNKNOWN_OPERATION)
        expectClosed()
    }
    clientSession(server) {
        send("PUB foo 17")
        expectErr(MAX_PAYLOAD_VIOLATION)
        expectClosed()
    }
    clientSession(server) {
        send("PUB foo")
        expectClosed()
    }
    assertTrue(server.server.clients().isEmpty() || server.server.clients().all { it.isClosed })
}

@Test
fun bigPayloadsSplitOverReads() = withServer({ limits { maxPayload = 1.MiB } }) { server ->
    val payload = "z".repeat(200_000)
    clientSession(server) {
        sub("big", sid = 1)
        sync()
        clientSession(server) {
            pub("big", payload)
            sync()
        }
        expectMsg("big", sid = 1, payload)
    }
}
