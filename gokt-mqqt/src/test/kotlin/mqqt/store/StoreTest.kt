package mqqt.store

import go.testing.T
import gokotlin.testing.subtest
import mqqt.codec.PacketId
import mqqt.codec.Properties
import mqqt.codec.Qos
import mqqt.codec.RetainHandling
import mqqt.codec.SubscriptionRequest
import mqqt.codec.UserProperty
import mqqt.session.Message
import mqqt.session.Outflight
import mqqt.session.Pending
import go.database.sql.open
import go.runtime.gosched
import kotlin.test.*

private fun message(topic: String, text: String, expiresAt: Long? = null, props: Properties? = null) =
    Message(topic, text.encodeToByteArray(), Qos.AtLeastOnce, false, "pub", 1000L, expiresAt, props)

/** A store implementation under test: [open] gives a fresh store, [reopen] the same data after a restart. */
class StoreKind(val name: String, val open: (T) -> Store, val reopen: (Store) -> Store)

private fun kinds(): List<StoreKind> {
    var path = ""
    return listOf(
        StoreKind("memory", { _ -> MemoryStore() }, { s -> s }),
        StoreKind("sqlite", { t -> path = t.tempDir() + "/mqtt.db"; openSqliteStore(path) }, { s -> s.close(); openSqliteStore(path) }),
    )
}

/** The same contract for both stores: write, restart, read back. */
private fun forEachStore(t: T, block: (Store, (Store) -> Store) -> Unit) {
    for (k in kinds()) t.subtest(k.name) { st -> block(k.open(st), k.reopen) }
}

@Test
fun sessionsSubscriptionsAndMessagesSurviveARestart(t: T) = forEachStore(t) { store, reopen ->
    store.sessionSaved(SessionRecord("a", 60, 0))
    store.sessionSaved(SessionRecord("a", 120, 5000)) // an update
    store.subscriptionSaved("a", SubscriptionRecord(SubscriptionRequest("x/+", Qos.ExactlyOnce, true, true, RetainHandling.DoNotSend), 7))
    store.subscriptionSaved("a", SubscriptionRecord(SubscriptionRequest("y", Qos.AtMostOnce), null))
    store.subscriptionSaved("a", SubscriptionRecord(SubscriptionRequest("gone", Qos.AtMostOnce), null))
    store.subscriptionDeleted("a", "gone")
    val props = Properties().apply {
        contentType = "text/plain"
        user.add(UserProperty("k", "v"))
    }
    store.inflightSaved("a", Outflight(PacketId(9), message("x/1", "first", 99_000L, props), Qos.AtLeastOnce, false, 7))
    val second = Outflight(PacketId(3), message("x/2", "second"), Qos.ExactlyOnce, true, null)
    store.inflightSaved("a", second)
    store.inflightSaved("a", second.asReleased()) // PUBREC: released, keeps its place
    store.inflightSaved("a", Outflight(PacketId(4), message("x/3", "acked"), Qos.AtLeastOnce, false, null))
    store.inflightDeleted("a", PacketId(4))
    for (i in 1L..3L) store.queued("a", Pending(i, message("q", "m$i"), Qos.AtLeastOnce, false, null))
    store.dequeued("a", 1)
    store.qos2Received("a", PacketId(5))
    store.qos2Received("a", PacketId(6))
    store.qos2Released("a", PacketId(5))
    store.sessionSaved(SessionRecord("b", 10, 1))
    store.subscriptionSaved("b", SubscriptionRecord(SubscriptionRequest("z", Qos.AtMostOnce), null))
    store.sessionDeleted("b")

    val state = reopen(store).load()
    assertEquals(listOf("a"), state.sessions.map { it.record.clientId })
    val a = state.sessions[0]
    assertEquals(120, a.record.expiry)
    assertEquals(5000, a.record.disconnectedAt)
    assertEquals(listOf("x/+", "y"), a.subscriptions.map { it.request.filter })
    val sub = a.subscriptions[0]
    assertEquals(Qos.ExactlyOnce, sub.request.qos)
    assertTrue(sub.request.noLocal && sub.request.retainAsPublished)
    assertEquals(RetainHandling.DoNotSend, sub.request.retainHandling)
    assertEquals(7, sub.identifier)
    assertNull(a.subscriptions[1].identifier)
    assertEquals(listOf(9, 3), a.inflight.map { it.id.value }, "in flight, oldest first")
    val f = a.inflight[0]
    assertEquals("first", f.message.payload.decodeToString())
    assertEquals(99_000L, f.message.expiresAt)
    assertEquals("text/plain", f.message.properties?.contentType)
    assertEquals("v", f.message.properties?.user?.single()?.value)
    assertEquals(7, f.subscriptionId)
    assertFalse(f.released)
    assertTrue(a.inflight[1].released)
    assertTrue(a.inflight[1].retain)
    assertNull(a.inflight[1].message.properties)
    assertEquals(listOf(2L, 3L), a.queued.map { it.seq })
    assertEquals("m2", a.queued[0].message.payload.decodeToString())
    assertEquals(listOf(6), a.qos2)
}

@Test
fun retainedMessagesSurviveARestart(t: T) = forEachStore(t) { store, reopen ->
    store.retainedSaved(Message("r/b", "two".encodeToByteArray(), Qos.ExactlyOnce, true, "c", 7L))
    store.retainedSaved(Message("r/a", "one".encodeToByteArray(), Qos.AtMostOnce, true, "c", 7L, 50_000L))
    store.retainedSaved(Message("r/c", "old".encodeToByteArray(), Qos.AtMostOnce, true, "c", 7L))
    store.retainedSaved(Message("r/c", "new".encodeToByteArray(), Qos.AtLeastOnce, true, "c", 8L))
    store.retainedSaved(Message("r/d", "cleared".encodeToByteArray(), Qos.AtMostOnce, true, "c", 7L))
    store.retainedDeleted("r/d")
    val state = reopen(store).load()
    assertEquals(listOf("r/a", "r/b", "r/c"), state.retained.map { it.topic })
    assertEquals(listOf("one", "two", "new"), state.retained.map { it.payload.decodeToString() })
    assertEquals(Qos.AtLeastOnce, state.retained[2].qos)
    assertEquals(50_000L, state.retained[0].expiresAt)
    assertTrue(state.retained.all { it.retain })
}

@Test
fun aBurstOfWritesIsBatched(t: T) = forEachStore(t) { store, reopen ->
    store.sessionSaved(SessionRecord("burst", 60, 0))
    for (i in 1..2000) store.inflightSaved("burst", Outflight(PacketId(i), message("t", "m$i"), Qos.AtLeastOnce, false, null))
    for (i in 1..1000) store.inflightDeleted("burst", PacketId(i))
    val state = reopen(store).load()
    assertEquals(1000, state.sessions.single().inflight.size)
    assertEquals(1001, state.sessions.single().inflight.first().id.value)
}

@Test
fun migrationsRunOnce(t: T) {
    val path = t.tempDir() + "/m.db"
    openSqliteStore(path).close()
    val again = openSqliteStore(path) // the schema exists: nothing runs twice
    again.sessionSaved(SessionRecord("x", 1, 0))
    assertEquals(1, again.load().sessions.size)
    assertEquals(0, again.failures.load())
    again.close()
}

@Test
fun awaitCommitReturnsWhenTheWritesBeforeItAreCommitted(t: T) {
    val path = t.tempDir() + "/c.db"
    val store = openSqliteStore(path)
    assertTrue(store.commitsLater)
    store.sessionSaved(SessionRecord("w", 60, 0))
    store.retainedSaved(Message("r", "kept".encodeToByteArray(), Qos.AtLeastOnce, true, "c", 7L))
    val signal = Chan<Boolean>(1)
    assertTrue(store.awaitCommit(signal, 0))
    // a second connection to the file sees committed transactions only
    val other = openSqliteStore(path)
    val state = other.load()
    assertEquals(listOf("w"), state.sessions.map { it.record.clientId })
    assertEquals(listOf("r"), state.retained.map { it.topic })
    other.close()
    store.retainedDeleted("r")
    assertTrue(store.awaitCommit(signal, 0), "the channel is reused")
    assertTrue(store.awaitCommit(signal, 0), "a batch of commits only")
    store.close()
    assertFalse(MemoryStore().commitsLater)
}

@Test
fun aFailedCommitIsReportedAlsoWhenItRanBeforeTheWait(t: T) {
    val path = t.tempDir() + "/f.db"
    val store = openSqliteStore(path)
    val other = open("sqlite", "file:$path")
    other.exec("DROP TABLE qos2")
    other.close()
    store.qos2Received("c", PacketId(1)) // fails: its table is gone
    // force the order: the writer has given up on the write before the wait is queued
    while (store.failures.load() == 0L) gosched()
    val signal = Chan<Boolean>(1)
    assertFalse(store.awaitCommit(signal, 0), "the write before the wait is lost")
    // the failed transaction was rolled back: the next one commits
    val before = store.failedCommits
    store.sessionSaved(SessionRecord("next", 60, 0))
    assertTrue(store.awaitCommit(signal, before))
    assertEquals(1, store.failures.load())
    store.close()
}
