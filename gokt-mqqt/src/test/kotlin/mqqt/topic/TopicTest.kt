package mqqt.topic

import go.testing.T
import gokotlin.concurrent.group
import gokotlin.testing.subtest
import mqqt.codec.Qos
import mqqt.codec.SubscriptionRequest
import kotlin.test.*

class ValidityCase(val text: String, val name: Boolean, val filter: Boolean, val clause: String)

@Test
fun topicValidationTable(t: T) {
    val cases = listOf(
        ValidityCase("a/b", true, true, "plain"),
        ValidityCase("/", true, true, "[MQTT-4.7.1-1] a single separator is two empty levels"),
        ValidityCase("a//b", true, true, "empty level"),
        ValidityCase("", false, false, "[MQTT-4.7.3-1] empty"),
        ValidityCase("a/+", false, true, "[MQTT-4.7.1-3] + takes a level"),
        ValidityCase("+", false, true, "single +"),
        ValidityCase("+/+/#", false, true, "mixed"),
        ValidityCase("#", false, true, "[MQTT-4.7.1-2] # alone"),
        ValidityCase("a/#", false, true, "# last"),
        ValidityCase("a/#/b", false, false, "[MQTT-4.7.1-2] # not last"),
        ValidityCase("a#", false, false, "[MQTT-4.7.1-2] # with other characters"),
        ValidityCase("a/b+", false, false, "[MQTT-4.7.1-3] + with other characters"),
        ValidityCase("\$SYS/broker", true, true, "\$ topic"),
        ValidityCase("\$share/g/a/+", false, true, "[MQTT-4.8.2-1] shared"),
        ValidityCase("\$share//a", true, false, "[MQTT-4.8.2-1] empty share name"),
        ValidityCase("\$share/g", true, false, "[MQTT-4.8.2-2] no filter after the group"),
        ValidityCase("\$share/g+/a", false, false, "[MQTT-4.8.2-2] wildcard in the share name"),
        ValidityCase("\$share/g/", true, false, "[MQTT-4.8.2-2] empty filter after the group"),
    )
    for (c in cases) {
        t.subtest(c.clause) { _ ->
            assertEquals(c.name, c.text.isValidTopicName(), "name '${c.text}'")
            assertEquals(c.name, TopicName.of(c.text) != null, "TopicName.of('${c.text}')")
            assertEquals(c.filter, TopicFilter.parse(c.text) != null, "filter '${c.text}'")
        }
    }
    val shared = assertNotNull(TopicFilter.parse("\$share/workers/jobs/#"))
    assertEquals("workers", shared.shareGroup)
    assertEquals("jobs/#", shared.filter)
    assertEquals("\$share/workers/jobs/#", shared.raw)
}

class MatchCase(val filter: String, val topic: String, val match: Boolean)

@Test
fun matchTable(t: T) {
    val cases = listOf(
        MatchCase("a/b", "a/b", true), MatchCase("a/b", "a/c", false), MatchCase("a/+", "a/b", true),
        MatchCase("a/+", "a/b/c", false), MatchCase("a/+", "a/", true), MatchCase("a/#", "a", true),
        MatchCase("a/#", "a/b/c", true), MatchCase("#", "a/b", true), MatchCase("+/+", "/a", true),
        MatchCase("+", "/a", false), MatchCase("#", "\$SYS/x", false), MatchCase("+/x", "\$SYS/x", false),
        MatchCase("\$SYS/#", "\$SYS/x", true), MatchCase("\$SYS/+", "\$SYS/x", true), MatchCase("a/+/c", "a/b/c", true),
        MatchCase("a/b/#", "a/b", true), MatchCase("a/b/c", "a/b", false), MatchCase("a/b", "a/b/c", false),
    )
    for (c in cases) {
        t.subtest("${c.filter} vs ${c.topic}") { _ ->
            assertEquals(c.match, matches(c.filter, c.topic), "matches")
            val trie = SubscriptionTrie<String>()
            trie.subscribe(sub("c", c.filter))
            val out = mutableListOf<Subscription<String>>()
            trie.match(c.topic, out)
            assertEquals(c.match, out.size == 1, "trie")
        }
    }
}

private fun sub(client: String, filter: String, qos: Qos = Qos.AtMostOnce): Subscription<String> {
    val f = assertNotNull(TopicFilter.parse(filter), filter)
    return Subscription(client, client, f, SubscriptionRequest(filter, qos))
}

private fun SubscriptionTrie<String>.clientsFor(topic: String): List<String> {
    val out = mutableListOf<Subscription<String>>()
    match(topic, out)
    return out.map { it.clientId }.sorted()
}

@Test
fun trieSubscribeReplaceUnsubscribe() {
    val trie = SubscriptionTrie<String>()
    assertTrue(trie.subscribe(sub("a", "s/+")))
    assertTrue(trie.subscribe(sub("b", "s/#")))
    assertTrue(trie.subscribe(sub("c", "s/x")))
    assertFalse(trie.subscribe(sub("a", "s/+", Qos.ExactlyOnce)), "[MQTT-3.8.4-3] replaces")
    assertEquals(3L, trie.size)
    assertEquals(listOf("a", "b", "c"), trie.clientsFor("s/x"))
    val out = mutableListOf<Subscription<String>>()
    trie.match("s/y", out)
    assertEquals(Qos.ExactlyOnce, out.first { it.clientId == "a" }.qos)

    assertTrue(trie.unsubscribe("a", assertNotNull(TopicFilter.parse("s/+"))))
    assertFalse(trie.unsubscribe("a", assertNotNull(TopicFilter.parse("s/+"))), "gone already")
    assertFalse(trie.unsubscribe("zz", assertNotNull(TopicFilter.parse("no/such"))))
    assertEquals(listOf("b", "c"), trie.clientsFor("s/x"))
    trie.unsubscribe("b", assertNotNull(TopicFilter.parse("s/#")))
    trie.unsubscribe("c", assertNotNull(TopicFilter.parse("s/x")))
    assertEquals(0L, trie.size)
    assertEquals(emptyList(), trie.clientsFor("s/x"))
}

@Test
fun trieDollarRule() {
    val trie = SubscriptionTrie<String>()
    trie.subscribe(sub("all", "#"))
    trie.subscribe(sub("plus", "+/broker"))
    trie.subscribe(sub("sys", "\$SYS/#"))
    assertEquals(listOf("sys"), trie.clientsFor("\$SYS/broker"), "[MQTT-4.7.2-1]")
    assertEquals(listOf("all", "plus"), trie.clientsFor("x/broker"))
}

@Test
fun trieSharedGroupsDeliverToOneMemberRoundRobin() {
    val trie = SubscriptionTrie<String>()
    for (w in listOf("w1", "w2", "w3")) trie.subscribe(sub(w, "\$share/g/jobs/+"))
    trie.subscribe(sub("other", "\$share/h/jobs/#"))
    trie.subscribe(sub("plain", "jobs/1"))
    val seen = mutableMapOf<String, Int>()
    repeat(30) {
        val got = trie.clientsFor("jobs/1")
        assertEquals(3, got.size, "one per group plus the plain subscriber: $got")
        assertTrue("plain" in got && "other" in got)
        val w = got.first { it.startsWith("w") }
        seen[w] = (seen[w] ?: 0) + 1
    }
    assertEquals(mapOf("w1" to 10, "w2" to 10, "w3" to 10), seen, "round robin")
    trie.unsubscribe("w2", assertNotNull(TopicFilter.parse("\$share/g/jobs/+")))
    repeat(4) { assertFalse("w2" in trie.clientsFor("jobs/9")) }
    assertEquals(4L, trie.size)
}

@Test
fun trieConcurrentMatchAndSubscribe() {
    // run under -race: matches share the read lock while subscribes and unsubscribes take the write lock
    val trie = SubscriptionTrie<String>()
    for (i in 0 until 50) trie.subscribe(sub("c$i", "t/$i/+"))
    group {
        repeat(4) { w ->
            go {
                val out = mutableListOf<Subscription<String>>()
                repeat(2000) { i ->
                    out.clear()
                    trie.match("t/${i % 50}/x", out)
                    assertTrue(out.size <= 2, "worker $w")
                }
            }
        }
        go {
            repeat(500) { i ->
                trie.subscribe(sub("n$i", "t/${i % 50}/#"))
                trie.unsubscribe("n$i", assertNotNull(TopicFilter.parse("t/${i % 50}/#")))
            }
        }
    }
    assertEquals(50L, trie.size)
}

@Test
fun retainedTreeMatching() {
    val tree = RetainedTree<String>()
    tree.set("a/b", "ab")
    tree.set("a/c", "ac")
    tree.set("a", "a")
    tree.set("a/b/c", "abc")
    tree.set("\$SYS/x", "sys")
    fun m(filter: String): List<String> = mutableListOf<String>().also { tree.matching(filter, it) }
    assertEquals(listOf("ab", "ac"), m("a/+"))
    assertEquals(listOf("a", "ab", "abc", "ac"), m("a/#"))
    assertEquals(listOf("a", "ab", "abc", "ac"), m("#"), "[MQTT-4.7.2-1] # does not see \$SYS")
    assertEquals(listOf("sys"), m("\$SYS/#"))
    assertEquals(listOf("abc"), m("+/+/c"))
    assertEquals(5, tree.size)
    tree.set("a/b", null)
    assertEquals(listOf("ac"), m("a/+"), "[MQTT-3.3.1-10] cleared")
    tree.set("nothing/here", null)
    assertEquals(4, tree.size)
    assertEquals("abc", tree.get("a/b/c"))
    assertNull(tree.get("a/b"))
    assertEquals(listOf("sys", "a", "abc", "ac"), tree.all())
}

@Test
fun forEachLevelSplitsLikeTheSpec() {
    val levels = mutableListOf<String>()
    "a//b/".forEachLevel { levels.add(it) }
    assertEquals(listOf("a", "", "b", ""), levels)
}
