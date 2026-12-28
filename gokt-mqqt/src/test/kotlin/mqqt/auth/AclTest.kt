@file:GoExternalTest // mqqt.config, which the ACL test builds its rules with, imports mqqt.auth

package mqqt.auth

import go.testing.T
import gokotlin.GoExternalTest
import gokotlin.testing.subtest
import mqqt.codec.ProtocolVersion
import mqqt.config.brokerOptions
import mqqt.session.ClientInfo
import kotlin.test.*

private fun client(id: String, user: String?) = ClientInfo(id, user, "test", ProtocolVersion.V311)

/** Rules by user pattern, plus a guest rule and a whitelist fallback. */
private val acl = brokerOptions {
    listen(tcp(":1"))
    acl {
        "sensor-*" may { publish("sensors/%c/#") }
        "dashboard" may { subscribe("sensors/#", "\$SYS/#") }
        "guest" mayNot { publish("#") }
        "guest" may { subscribe("public/+") }
        "%u-owner" may { pubsub("home/%u/#") }
        deny { publish("\$SYS/#") }
        allow { pubsub("chat/#") }
        fallback = Deny
    }
}.acl

class AclCase(val name: String, val client: ClientInfo, val publish: String?, val subscribe: String?, val allowed: Boolean)

@Test
fun aclMatrix(t: T) {
    val s1 = client("s1", "sensor-1")
    val dash = client("d", "dashboard")
    val guest = client("g", "guest")
    val anon = client("a", null)
    val cases = listOf(
        AclCase("sensor publishes below its own client id (%c)", s1, "sensors/s1/temp", null, true),
        AclCase("sensor publishes below another client id", s1, "sensors/s2/temp", null, false),
        AclCase("sensor may not subscribe (fallback deny)", s1, null, "sensors/#", false),
        AclCase("dashboard subscribes to all sensors", dash, null, "sensors/#", true),
        AclCase("dashboard subscribes to a narrower filter", dash, null, "sensors/+/temp", true),
        AclCase("dashboard subscribes to \$SYS", dash, null, "\$SYS/broker/uptime", true),
        AclCase("dashboard may not publish to sensors", dash, "sensors/s1/temp", null, false),
        AclCase("guest is denied every publish (first match wins over chat/#)", guest, "chat/room", null, false),
        AclCase("guest subscribes to public/+", guest, null, "public/news", true),
        AclCase("guest may not widen public/+ to public/#", guest, null, "public/#", false),
        AclCase("everyone may chat", anon, "chat/room", null, true),
        AclCase("nobody publishes to \$SYS", dash, "\$SYS/broker/uptime", null, false),
        AclCase("fallback deny for anonymous", anon, "other", null, false),
        AclCase("a client id with a / does not match %c (allow rule)", client("s1/x", "sensor-1"), "sensors/s1/x/t", null, false),
    )
    for (c in cases) {
        t.subtest(c.name) { _ ->
            c.publish?.let { assertEquals(c.allowed, acl.canPublish(c.client, it), "publish $it") }
            c.subscribe?.let { assertEquals(c.allowed, acl.canSubscribe(c.client, it), "subscribe $it") }
        }
    }
}

@Test
fun coversTable() {
    assertTrue(covers("a/#", "a/b/c"))
    assertTrue(covers("a/#", "a"))
    assertTrue(covers("a/+", "a/+"))
    assertTrue(covers("#", "x/#"))
    assertFalse(covers("#", "\$SYS/x"), "[MQTT-4.7.2-1]")
    assertFalse(covers("a/+", "a/#"))
    assertFalse(covers("a/b", "a/+"))
    assertFalse(covers("a/+", "a/b/c"))
    assertTrue(covers("+/b", "x/b"))
    assertFalse(covers("+/b", "\$SYS/b"))
}

@Test
fun globs() {
    assertTrue(globMatches("sensor-*", "sensor-12"))
    assertTrue(globMatches("sensor-*", "sensor-"))
    assertFalse(globMatches("sensor-*", "sensor"))
    assertTrue(globMatches("*", ""))
    assertTrue(globMatches("a?c", "abc"))
    assertFalse(globMatches("a?c", "ac"))
    assertTrue(globMatches("*-*-x", "a-b-c-x"))
    assertFalse(globMatches("*-x", "a-y"))
}

@Test
fun passwords() {
    val auth = Authenticator(listOf(User("alice", "secret"), User("sensor-*", "s")), allowAnonymous = false)
    assertTrue(auth.check("alice", "secret".encodeToByteArray()))
    assertFalse(auth.check("alice", "wrong".encodeToByteArray()))
    assertFalse(auth.check("alice", null))
    assertTrue(auth.check("sensor-9", "s".encodeToByteArray()))
    assertFalse(auth.check("bob", "secret".encodeToByteArray()))
    assertFalse(auth.check(null, null), "no anonymous clients")
    assertTrue(Authenticator(listOf(User("alice", "secret")), allowAnonymous = true).check(null, null))
    assertTrue(Authenticator.Open.check("anyone", null))
}
