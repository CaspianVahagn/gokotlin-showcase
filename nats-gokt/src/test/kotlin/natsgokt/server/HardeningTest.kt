package natsgokt.server

import go.net.Conn
import go.runtime.numGoroutine
import go.testing.T
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.seconds
import gokotlin.testing.subtest
import natsgokt.auth.covers
import natsgokt.config.*
import natsgokt.testkit.*
import kotlin.test.*

@Test
fun maxConnectionsRefusesTheNextClient() = withServer({ limits { maxConnections = 2 } }) { server ->
    val a = openClient(server)
    val b = openClient(server)
    try {
        a.sync()
        b.sync()
        clientSession(server, null) {
            expectErr("maximum connections exceeded")
            expectClosed()
        }
        assertEquals(2L, server.server.stats.connections.load())
    } finally {
        a.conn.close()
        b.conn.close()
    }
}

@Test
fun maxSubscriptionsRefusesWithoutClosing() = withServer({ limits { maxSubscriptions = 2 } }) { server ->
    clientSession(server) {
        sub("a", sid = 1)
        sub("b", sid = 2)
        sub("c", sid = 3)
        expectErr("maximum subscriptions exceeded")
        pub("a", "still open")
        expectMsg("a", sid = 1, "still open")
    }
}

@Test
fun maxPayloadIsAdvertised() = withServer({ limits { maxPayload = 64.bytes } }) { server ->
    session(connectTo(server)) {
        assertTrue(expectInfo().contains("\"max_payload\":64"))
    }
}

@Test
fun slowConsumerIsCutOff() = withServer({
    limits {
        maxPayload = 1.KiB
        slowConsumer { pendingBytes = 64.KiB }
    }
}) { server ->
    // a subscriber that never reads: the kernel buffers fill, then its outbound buffer passes 64 KiB
    val slow = openClient(server)
    try {
        slow.sub("firehose", sid = 1)
        slow.sync()
        val payload = "x".repeat(1000)
        clientSession(server) {
            var sent = 0
            while (server.server.stats.slowConsumers.load() == 0L && sent < 200_000) {
                pub("firehose", payload)
                sent++
            }
            sync()
            assertTrue(sent < 200_000, "no slow consumer after $sent messages")
        }
        assertTrue(eventually { server.server.clients().isEmpty() }, "the slow client is gone")
        assertEquals(1L, server.server.stats.slowConsumers.load())
    } finally {
        slow.conn.close()
    }
}

private val USERS: ServerOptionsBuilder.() -> Unit = {
    auth {
        user("alice", password = "secret") {
            publish { allow("orders.>"); deny("orders.secret") }
            subscribe { allow("orders.*", "_INBOX.>") }
        }
        user("bob", password = "pw")
        token("t0ken")
    }
}

@Test
fun authentication(t: T) = withServer(USERS) { server ->
    data class Case(val name: String, val connect: String, val accepted: Boolean)
    val cases = listOf(
        Case("user", "{\"verbose\":true,\"user\":\"bob\",\"pass\":\"pw\"}", true),
        Case("wrong password", "{\"verbose\":true,\"user\":\"bob\",\"pass\":\"nope\"}", false),
        Case("unknown user", "{\"verbose\":true,\"user\":\"eve\",\"pass\":\"pw\"}", false),
        Case("token", "{\"verbose\":true,\"auth_token\":\"t0ken\"}", true),
        Case("wrong token", "{\"verbose\":true,\"auth_token\":\"t0ken!\"}", false),
        Case("no credentials", "{\"verbose\":true}", false),
    )
    for (c in cases) t.subtest(c.name) {
        session(connectTo(server)) {
            assertTrue(expectInfo().contains("\"auth_required\":true"))
            send("CONNECT ${c.connect}")
            if (c.accepted) {
                expectOk()
                sync()
            } else {
                expectErr("Authorization Violation")
                expectClosed()
            }
        }
    }
}

@Test
fun opsBeforeConnectNeedAuth() = withServer(USERS) { server ->
    clientSession(server, null) {
        send("SUB orders.new 1")
        expectErr("Authorization Violation")
        expectClosed()
    }
}

@Test
fun publishBeforeConnectIsRefusedWithoutItsPayload() = withServer(USERS) { server ->
    clientSession(server, null) {
        sendRaw("PUB orders.x 1")
        expectErr("Authorization Violation")
        expectClosed()
    }
}

@Test
fun authTimeout() = withServer({ USERS(); limits { authTimeout = 100.milliseconds } }) { server ->
    clientSession(server, null) {
        expectErr("Authentication Timeout")
        expectClosed()
    }
}

@Test
fun coversTable(t: T) {
    data class Case(val pattern: String, val filter: String, val covered: Boolean)
    val cases = listOf(
        Case("foo", "foo", true), Case("foo", "bar", false), Case("foo.*", "foo.bar", true), Case("foo.*", "foo.*", true),
        Case("foo.*", "foo.>", false), Case("foo.*", "foo.bar.baz", false), Case("foo.>", "foo.bar.baz", true),
        Case("foo.>", "foo.*", true), Case("foo.>", "foo", false), Case(">", "anything.at.all", true), Case("*.bar", "foo.bar", true),
        Case("*.bar", "*.bar", true), Case("*.bar", "*.baz", false), Case("foo.bar", "foo.*", false),
    )
    for (c in cases) t.subtest("${c.pattern} covers ${c.filter}") { assertEquals(c.covered, covers(c.pattern, c.filter)) }
}

@Test
fun permissionMatrix(t: T) = withServer(USERS) { server ->
    // alice: publish orders.> except orders.secret; subscribe orders.* and _INBOX.>
    data class Case(val op: String, val subject: String, val queue: String?, val allowed: Boolean)
    val cases = listOf(
        Case("pub", "orders.new", null, true),
        Case("pub", "orders.eu.new", null, true),
        Case("pub", "orders.secret", null, false),
        Case("pub", "billing", null, false),
        Case("sub", "orders.new", null, true),
        Case("sub", "orders.*", null, true),
        Case("sub", "orders.*", "workers", true),
        Case("sub", "orders.>", null, false),
        Case("sub", "orders.>", "workers", false),
        Case("sub", "_INBOX.abc", null, true),
        Case("sub", "billing", null, false),
    )
    for (c in cases) t.subtest("${c.op} ${c.subject} ${c.queue ?: ""}") {
        clientSession(server, "{\"verbose\":false,\"pedantic\":false,\"user\":\"alice\",\"pass\":\"secret\"}") {
            if (c.op == "pub") {
                sub("orders.>", sid = 1) // refused for alice, so a pub is seen through bob below
                expectErr("Permissions Violation for Subscription to \"orders.>\"")
                pub(c.subject, "x")
                if (!c.allowed) expectErr("Permissions Violation for Publish to \"${c.subject}\"")
                sync()
            } else {
                if (c.queue == null) sub(c.subject, sid = 7) else sub(c.subject, sid = 7, queue = c.queue)
                if (!c.allowed) {
                    val queuePart = if (c.queue == null) "" else " using queue \"${c.queue}\""
                    expectErr("Permissions Violation for Subscription to \"${c.subject}\"$queuePart")
                }
                sync()
                assertEquals(if (c.allowed) 1 else 0, server.server.clients().last().subscriptionCount)
            }
        }
    }
}

@Test
fun denyRuleFiltersAWildcardSubscription() = withServer({
    auth {
        user("carol", password = "pw") { subscribe { allow(">"); deny("orders.secret") } }
        user("bob", password = "pw")
    }
}) { server ->
    clientSession(server, "{\"verbose\":false,\"pedantic\":false,\"user\":\"carol\",\"pass\":\"pw\"}") {
        sub("orders.*", sid = 1)
        sync()
        clientSession(server, "{\"verbose\":false,\"pedantic\":false,\"user\":\"bob\",\"pass\":\"pw\"}") {
            pub("orders.secret", "hidden")
            pub("orders.new", "seen")
            sync()
        }
        assertEquals(listOf("seen"), drain().map { it.payload })
    }
}

@Test
fun staleConnectionIsClosed() = withServer({ limits { pingInterval = 50.milliseconds; maxPingsOut = 2 } }) { server ->
    clientSession(server) {
        expect("PING")
        expect("PING")
        expectErr("Stale Connection")
        expectClosed()
    }
}

@Test
fun answeredPingsKeepAConnection() = withServer({ limits { pingInterval = 30.milliseconds; maxPingsOut = 1 } }) { server ->
    clientSession(server) {
        repeat(4) {
            expect("PING")
            send("PONG")
        }
        sync()
    }
}

@Test
fun drainDeliversInFlightMessages() {
    val running = Server(serverOptions { listen("127.0.0.1", 0) }).start()
    val subscriber = openClient(running)
    try {
        subscriber.sub("work", sid = 1)
        subscriber.sync()
        clientSession(running) {
            repeat(1000) { pub("work", "job$it") }
            sync()
        }
        // the subscriber has read nothing yet: its messages are queued in the server or the kernel when the drain starts
        running.shutdown()
        val got = buildList {
            while (true) {
                val line = subscriber.readLine()
                if (line.startsWith("INFO ")) {
                    assertTrue(line.contains("\"ldm\":true"), line)
                    break
                }
                add(line.split(" ")[1].also { subscriber.readPayload(line.split(" ").last().toInt()) })
            }
        }
        assertEquals(1000, got.size)
        subscriber.expectClosed()
    } finally {
        subscriber.conn.close()
    }
}

@Test
fun monitoringJson() = withServer({ serverName = "mon"; http(0) }) { server ->
    clientSession(server, "{\"verbose\":false,\"pedantic\":false,\"name\":\"probe\",\"lang\":\"kotlin\"}") {
        sub("orders.*", sid = 1)
        pub("orders.new", "hi")
        expectMsg("orders.new", sid = 1, "hi")
        val varz = monitorGet(server, "/varz")
        for (field in listOf("\"server_name\":\"mon\"", "\"connections\":1", "\"subscriptions\":1", "\"in_msgs\":1", "\"out_msgs\":1",
            "\"max_payload\":1048576", "\"ping_interval\":120000000000")) {
            assertTrue(varz.contains(field), "$field in $varz")
        }
        val connz = monitorGet(server, "/connz?subs=1")
        for (field in listOf("\"num_connections\":1", "\"name\":\"probe\"", "\"lang\":\"kotlin\"", "\"subscriptions_list\":[\"orders.*\"]")) {
            assertTrue(connz.contains(field), "$field in $connz")
        }
        val subsz = monitorGet(server, "/subsz?subs=1")
        assertTrue(subsz.contains("\"num_subscriptions\":1") && subsz.contains("\"subject\":\"orders.*\""), subsz)
        assertEquals("{\"status\":\"ok\"}\n", monitorGet(server, "/healthz"))
    }
}

@Test
fun noGoroutineLeaks() {
    val before = numGoroutine()
    repeat(3) {
        withServer({ limits { pingInterval = 20.milliseconds } }) { server ->
            val clients = List(5) { openClient(server) }
            for (c in clients) {
                c.sub("x", sid = 1)
                c.sync()
            }
            clientSession(server) { pub("x", "y"); sync() }
            clients.forEach { it.conn.close() }
        }
    }
    assertTrue(eventually { numGoroutine() <= before }, "goroutines before $before, after ${numGoroutine()}")
}
