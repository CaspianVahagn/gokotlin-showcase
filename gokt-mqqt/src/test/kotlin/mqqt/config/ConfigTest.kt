package mqqt.config

import gokotlin.concurrent.seconds
import mqqt.auth.Access
import mqqt.codec.ProtocolVersion
import kotlin.test.*

@Test
fun aFullConfigurationBuilds() {
    val o = brokerOptions {
        listen(tcp(":1883"))
        http(":8080")
        protocol { v311(); v5() }
        limits {
            maxPacketSize = 256.KiB
            maxClients = 50_000
            maxInflight = 64
            keepAliveGrace = 1.5
            outboundQueue = 1024
            onFullQueue = DropQos0ThenDisconnect
        }
        auth {
            user("sensor-*", password = "s3cret")
            user("dashboard", password = "d4sh")
        }
        acl {
            "sensor-*" may { publish("sensors/%c/#") }
            "dashboard" may { subscribe("sensors/#", "\$SYS/#") }
            deny { publish("\$SYS/#") }
        }
        retained { maxMessages = 100_000 }
        store(sqlite("data/mqtt.db")) { sessionExpiry = 7.days }
        hooks {
            onConnect { _ -> }
            onPublish(filter("audit/#")) { _ -> }
        }
    }
    assertEquals(":1883", o.listeners.single().address)
    assertEquals(":8080", o.httpAddress)
    assertEquals(setOf(ProtocolVersion.V311, ProtocolVersion.V5), o.protocols)
    assertEquals(262_144L, o.limits.maxPacketSize.bytes)
    assertEquals(OnFullQueue.DropQos0ThenDisconnect, o.limits.onFullQueue)
    assertEquals(2, o.authenticator.users.size)
    assertFalse(o.authenticator.allowAnonymous, "users listed: no anonymous clients unless asked for")
    assertEquals(3, o.acl.rules.size)
    assertEquals(Access.Deny, o.acl.rules[2].access)
    val kind = assertIs<StoreKind.Sqlite>(o.store.kind)
    assertEquals("data/mqtt.db", kind.path)
    assertEquals((7 * 24 * 3600).seconds, o.store.sessionExpiry)
    assertEquals(1, o.hooks.onPublish.size)
    assertTrue(o.hooks.onPublish[0].wants("audit/x"))
    assertFalse(o.hooks.onPublish[0].wants("other"))
}

@Test
fun defaults() {
    val o = brokerOptions { listen(tcp(":1883")) }
    assertEquals(setOf(ProtocolVersion.V311, ProtocolVersion.V5), o.protocols, "both protocol levels by default")
    assertTrue(o.authenticator.allowAnonymous)
    assertFalse(o.authenticator.enabled)
    assertEquals(0, o.acl.rules.size)
    assertIs<StoreKind.Memory>(o.store.kind)
    assertTrue(o.store.ackAfterCommit, "acks of stored messages wait for the commit by default")
    assertFalse(brokerOptions { listen(tcp(":1883")); store(sqlite("x.db")) { ackAfterCommit = false } }.store.ackAfterCommit)
    assertTrue(o.hooks.isEmpty)
    assertNull(o.httpAddress)
}

@Test
fun everyProblemIsReportedAtOnce() {
    val e = assertFailsWith<ConfigException> {
        brokerOptions {
            http("no-port")
            limits {
                maxPacketSize = 4.bytes
                maxInflight = 0
                keepAliveGrace = 0.5
                outboundQueue = 0
            }
            auth { user("dashboard", password = env("GOKT_MQQT_UNSET_VARIABLE")) }
            acl {
                "x" may { publish("a/#/b") }
                "y" may { }
            }
            store(sqlite("")) { sessionExpiry = 0.seconds }
        }
    }
    assertEquals(
        listOf(
            "listen: no listener (add listen(tcp(\":1883\")))",
            "http: 'no-port' is not host:port",
            "limits.maxPacketSize: 4 B is outside 16 B .. 256 MiB",
            "limits.maxInflight: 0 is outside 1..65535",
            "limits.keepAliveGrace: 0.5, must be at least 1.0 ([MQTT-3.1.2-24] allows 1.5)",
            "limits.outboundQueue: 0, must be at least 1",
            "auth: user 'dashboard' has an empty password (is the environment variable set?)",
            "acl: rule 1: 'a/#/b' is not a valid topic filter",
            "acl: rule 2 (y) names no topic",
            "store.sessionExpiry: must be positive",
            "store: sqlite path is empty",
        ),
        e.problems,
    )
    assertTrue(e.message!!.startsWith("invalid broker configuration:\n  listen: no listener"))
}

@Test
fun duplicateListeners() {
    val e = assertFailsWith<ConfigException> {
        brokerOptions {
            listen(tcp(":1883"))
            listen(tcp(":1883"))
        }
    }
    assertEquals(listOf("listen: :1883 is given twice"), e.problems)
}

@Test
fun invalidHookFilter() {
    val e = assertFailsWith<ConfigException> { brokerOptions { listen(tcp(":1")); hooks { onPublish(filter("a#")) { _ -> } } } }
    assertEquals(listOf("hooks: 'a#' is not a valid topic filter"), e.problems)
}

@Test
fun unitsAreGoValues() {
    assertEquals(1024L, 1.KiB.bytes)
    assertEquals(3L * 1024 * 1024, 3.MiB.bytes)
    assertEquals("256 KiB", 256.KiB.toString())
    assertEquals("3 MiB", 3.MiB.toString())
    assertEquals("17 B", 17.bytes.toString())
    assertTrue(1.KiB < 1.MiB)
    assertEquals(86_400.seconds, 1.days)
}

@Test
fun flagsOverrideTheDsl() {
    val base = brokerOptions {
        listen(tcp(":1883"))
        listen(tcp("127.0.0.1:1884"))
        http(":8080")
    }
    val cl = base.withFlags(listOf("-p", "11883", "--http", ":18080", "--store", "x.db", "--sys-interval", "0s", "--parity-auth"))
    assertEquals(listOf(":11883", "127.0.0.1:11883"), cl.options.listeners.map { it.address })
    assertEquals(":18080", cl.options.httpAddress)
    assertEquals("x.db", assertIs<StoreKind.Sqlite>(cl.options.store.kind).path)
    assertEquals(0.seconds, cl.options.sysInterval)
    assertTrue(cl.parityAuth)
    assertTrue(cl.options.authenticator.check("alice", "secret".encodeToByteArray()))
    assertFalse(cl.options.authenticator.check(null, null))

    val same = base.withFlags(emptyList()).options
    assertEquals(listOf(":1883", "127.0.0.1:1884"), same.listeners.map { it.address })
    assertEquals(10.seconds, same.sysInterval)
    assertIs<StoreKind>(same.store.kind)

    val e = assertFails { base.withFlags(listOf("--no-such-flag")) }
    assertTrue(e.message!!.contains("flag provided but not defined: -no-such-flag"), e.message)
}
