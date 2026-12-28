package natsgokt.subject

import gokotlin.concurrent.*
import kotlin.test.*

private class S(val id: Int) {
    override fun toString() = "$id"
}

private fun Sublist<S>.ids(subject: String): List<Int> = match(subject.encodeToByteArray()).plain.map { it.id }

@Test
fun matchOrderIsNatsServers() {
    // the order the wildcards parity session shows for nats-server v2.15.4
    val sl = Sublist<S>()
    for ((i, subject) in listOf("foo.*", "foo.>", "foo.bar", ">", "*.bar.*").withIndex()) assertTrue(sl.insert(subject, null, S(i + 1)))
    assertEquals(listOf(4, 2, 3, 1), sl.ids("foo.bar"))
    assertEquals(listOf(4, 5, 2), sl.ids("foo.bar.baz"))
    assertEquals(listOf(4), sl.ids("foo"))
    assertEquals(listOf(4), sl.ids("bar"))
    assertEquals(emptyList(), sl.ids("foo..bar"))
    assertEquals(emptyList(), sl.ids("foo."))
    assertEquals(5L, sl.count)
}

@Test
fun literalWildcardTokenInAPublishMatchesOnlyWildcards() {
    val sl = Sublist<S>()
    sl.insert("foo.*", null, S(1))
    sl.insert("foo.bar", null, S(2))
    assertEquals(listOf(1), sl.ids("foo.*"))
}

@Test
fun invalidSubjectsAreRefused() {
    val sl = Sublist<S>()
    for (bad in listOf("", "a..b", "a.>.b", ".a", "a.")) assertFalse(sl.insert(bad, null, S(0)), bad)
    assertEquals(0L, sl.count)
}

@Test
fun queueGroupsMergeByNameAcrossNodes() {
    val sl = Sublist<S>()
    sl.insert("orders.*", "workers", S(1))
    sl.insert("orders.new", "workers", S(2))
    sl.insert("orders.>", "audit", S(3))
    sl.insert("orders.new", null, S(4))
    val r = sl.match("orders.new".encodeToByteArray())
    assertEquals(listOf(4), r.plain.map { it.id })
    assertEquals(listOf("audit" to listOf(3), "workers" to listOf(2, 1)), r.queues.map { it.name to it.members.map { m -> m.id } })
}

@Test
fun removeAndPrune() {
    val sl = Sublist<S>()
    val a = S(1)
    val b = S(2)
    val q = S(3)
    sl.insert("a.b.c", null, a)
    sl.insert("a.b.c", null, b)
    sl.insert("a.*.c", "g", q)
    assertFalse(sl.remove("a.b.c", null, S(1)), "only the same object")
    assertFalse(sl.remove("a.b", null, a), "other subject")
    assertTrue(sl.remove("a.b.c", null, a))
    assertEquals(listOf(2), sl.ids("a.b.c"))
    assertTrue(sl.remove("a.b.c", null, b))
    assertFalse(sl.remove("a.*.c", "h", q), "other queue")
    assertTrue(sl.remove("a.*.c", "g", q))
    assertTrue(sl.match("a.b.c".encodeToByteArray()).isEmpty)
    var left = 0
    sl.forEach { _, _, _ -> left++ }
    assertEquals(0, left)
    assertEquals(0L, sl.count)
    // the pruned trie still takes new subscriptions on the same path
    sl.insert("a.b.c", null, a)
    assertEquals(listOf(1), sl.ids("a.b.c"))
}

@Test
fun forEachListsSubjectsAndQueues() {
    val sl = Sublist<S>()
    sl.insert("x.>", null, S(1))
    sl.insert("x.*.y", "q", S(2))
    val seen = mutableListOf<String>()
    sl.forEach { subject, queue, s -> seen.add("$subject ${queue ?: "-"} $s") }
    assertEquals(listOf("x.*.y q 2", "x.> - 1"), seen.sorted())
}

@Test
fun cacheFollowsTheGeneration() {
    val sl = Sublist<S>()
    val cache = MatchCache(sl, maxSize = 2)
    sl.insert("foo", null, S(1))
    val first = cache.match("foo".encodeToByteArray())
    assertSame(first, cache.match("foo".encodeToByteArray()), "a hit is the same result")
    sl.insert("foo", null, S(2))
    assertEquals(listOf(1, 2), cache.match("foo".encodeToByteArray()).plain.map { it.id }, "a new generation misses")
    // more subjects than maxSize: still right
    for (s in listOf("a", "b", "c", "foo")) cache.match(s.encodeToByteArray())
    assertEquals(listOf(1, 2), cache.match("foo".encodeToByteArray()).plain.map { it.id })
}

@Test
fun concurrentMatchesWhileSubscribing() {
    // run under -race: readers match while a writer inserts and removes
    val sl = Sublist<S>()
    val stable = S(0)
    sl.insert("orders.>", null, stable)
    val misses = AtomicLong()
    group {
        go {
            for (i in 0 until 500) {
                val s = S(i)
                sl.insert("orders.$i", null, s)
                sl.remove("orders.$i", null, s)
            }
        }
        repeat(4) { reader ->
            go {
                val cache = MatchCache(sl)
                for (i in 0 until 500) {
                    val r = if (i % 2 == 0) sl.match("orders.$reader".encodeToByteArray()) else cache.match("orders.$i".encodeToByteArray())
                    if (r.plain.none { it === stable }) misses.add(1)
                }
            }
        }
    }
    assertEquals(0L, misses.load(), "the stable subscription is always matched")
    assertEquals(1L, sl.count)
}
