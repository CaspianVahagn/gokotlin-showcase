package natsgokt.config

import gokotlin.concurrent.days
import gokotlin.concurrent.minutes
import gokotlin.concurrent.seconds
import kotlin.test.*

@Test
fun defaultsAreNatsServers() {
    val o = serverOptions { }
    assertEquals("0.0.0.0:4222", o.address)
    assertEquals(1.MiB, o.limits.maxPayload)
    assertEquals(4.KiB, o.limits.maxControlLine)
    assertEquals(2.minutes, o.limits.pingInterval)
    assertEquals(2, o.limits.maxPingsOut)
    assertEquals(64.MiB, o.limits.maxPending)
    assertFalse(o.limits.noFastProducerStall)
    assertTrue(serverOptions { limits { slowConsumer { noFastProducerStall = true } } }.limits.noFastProducerStall)
    assertFalse(o.auth.required)
    assertNull(o.httpPort)
    assertNull(o.store)
}

@Test
fun aFullConfigurationBuilds() {
    val o = serverOptions {
        listen("127.0.0.1", 14222)
        http(18222)
        limits {
            maxPayload = 2.MiB
            maxConnections = 10_000
            pingInterval = 30.seconds
            maxPingsOut = 3
            slowConsumer { pendingBytes = 32.MiB }
        }
        auth {
            user("alice", password = "s3cret") {
                publish { allow("orders.>"); deny("orders.internal.>") }
                subscribe { allow("_INBOX.>", "orders.*.status") }
            }
            token("t0k3n") { publish { allow(">") } }
        }
        store(sqlite("data/streams.db")) {
            stream("ORDERS") {
                subjects("orders.>")
                maxAge = 7.days
                consumer("billing") { ackWait = 30.seconds; maxDeliver = 5; maxInFlight = 256 }
            }
        }
    }
    assertEquals("127.0.0.1:14222", o.address)
    assertEquals(18222, o.httpPort)
    assertEquals(Limits(maxPayload = 2.MiB, maxConnections = 10_000, pingInterval = 30.seconds, maxPingsOut = 3, maxPending = 32.MiB), o.limits)
    val alice = o.auth.users.single()
    assertEquals(SubjectRules(listOf("orders.>"), listOf("orders.internal.>")), alice.permissions.publish)
    assertEquals(listOf("_INBOX.>", "orders.*.status"), alice.permissions.subscribe.allow)
    assertEquals(listOf(">"), o.auth.tokens.single().permissions.publish.allow)
    assertTrue(o.auth.required)
    val stream = o.store!!.streams.single()
    assertEquals("data/streams.db", o.store.path)
    assertEquals(listOf("orders.>"), stream.subjects)
    assertEquals((7 * 24).toLong() * 3600 * 1_000_000_000L, stream.maxAge.toLong())
    assertEquals(ConsumerConfig("billing", ackWait = 30.seconds, maxDeliver = 5, maxInFlight = 256), stream.consumers.single())
}

@Test
fun everyProblemIsListed() {
    val e = assertFailsWith<ConfigException> {
        serverOptions {
            listen(port = 70000)
            limits {
                maxPayload = 0.bytes
                maxPingsOut = 0
                slowConsumer { writeDeadline = 0.seconds }
            }
            auth {
                user("bob", password = "")
                user("bob", password = "x") { subscribe { allow("a..b") } }
                token("")
            }
            store(sqlite("s.db")) {
                stream("A.B") { }
                stream("C") { subjects("\$GS.x"); consumer("c") { maxDeliver = 0 } }
            }
        }
    }
    assertEquals(
        listOf(
            "port must be in 0..65535, was 70000",
            "maxPayload must be > 0, was 0 B",
            "maxPingsOut must be > 0, was 0",
            "slowConsumer.writeDeadline must be > 0, was 0s",
            "user 'bob' needs a password (was the environment variable set?)",
            "user 'bob': subscribe permission 'a..b' is not a valid subject",
            "user 'bob' is declared twice",
            "a token must not be empty (was the environment variable set?)",
            "stream name 'A.B' must be a non-empty token without '.', '*', '>' or spaces",
            "stream 'A.B' needs subjects",
            "stream 'C': subject '\$GS.x' is reserved (\$GS.>)",
            "stream 'C' consumer 'c': maxDeliver must be > 0, was 0",
        ),
        e.problems,
    )
}

@Test
fun flagsOverrideTheDsl() {
    val o = serverOptions { listen("127.0.0.1", 4222); http(8222) }
    assertEquals(o, o.withFlags(emptyList()))
    val f = o.withFlags(listOf("-p", "14222", "-a", "0.0.0.0", "--http", "18222", "--store", "x.db"))
    assertEquals("0.0.0.0:14222", f.address)
    assertEquals(18222, f.httpPort)
    assertEquals("x.db", f.store!!.path)
    assertFailsWith<ConfigException> { o.withFlags(listOf("-p", "99999")) }
    assertFails { o.withFlags(listOf("--nope")) }
}

@Test
fun byteSizes() {
    assertEquals(1048576L, 1.MiB.bytes)
    assertEquals("1 MiB", 1.MiB.toString())
    assertEquals("64 KiB", 64.KiB.toString())
    assertEquals("1500 B", 1500.bytes.toString())
    assertTrue(1.MiB > 1023.KiB)
}
