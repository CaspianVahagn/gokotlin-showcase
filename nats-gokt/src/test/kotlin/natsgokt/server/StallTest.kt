package natsgokt.server

import go.net.pipe
import gokotlin.concurrent.minutes
import gokotlin.concurrent.seconds
import kotlin.test.*
import natsgokt.config.ServerOptionsBuilder
import natsgokt.config.KiB
import natsgokt.testkit.Session

@Test
fun aStalledProducerGoesOnWhenTheGateOpens() {
    // times of a minute: only the gate can let the producer go on
    val budget = StallBudget(shortest = 1.minutes, longest = 1.minutes, total = 1.minutes)
    val gate = Chan<Unit>()
    go { gate.close() }
    budget.await(gate, atLimit = false)
    assertFalse(budget.exhausted, "waited ${budget.spent} ns")
}

@Test
fun aStalledProducerGoesOnAfterItsTime() {
    val budget = StallBudget()
    val never = Chan<Unit>()
    budget.await(never, atLimit = false)
    assertTrue(budget.spent >= 2_000_000L, "waited ${budget.spent} ns")
    var waits = 1
    while (!budget.exhausted) {
        budget.await(never, atLimit = true)
        assertTrue(++waits <= 5, "the total bounds the waits")
    }
    assertTrue(budget.spent >= 10_000_000L)
    budget.reset()
    assertFalse(budget.exhausted)
}

private val SMALL_PENDING: ServerOptionsBuilder.() -> Unit = {
    limits {
        maxPayload = 4.KiB
        slowConsumer { pendingBytes = 64.KiB }
    }
}

private val PAYLOAD = "x".repeat(1000)

/**
 * A subscriber of `slow` on a pipe that it stops reading: the writer blocks in its first write and everything after it stays
 * pending, so the number of pending bytes is exact.
 */
private inline fun withStuckSubscriber(running: RunningServer, test: (Client, Session) -> Unit) {
    val (mine, theirs) = pipe()
    val client = Client(running.server, theirs, 1000)
    go { client.runReader() }
    go { client.runWriter() }
    val session = Session(mine, 2.seconds)
    try {
        session.expectInfo()
        session.send("CONNECT $QUIET_CONNECT")
        session.sub("slow", sid = 1)
        session.sync()
        running.server.publishInternal("slow".encodeToByteArray(), null, -1, "first".encodeToByteArray())
        assertTrue(eventually { client.out.pending == 0 }, "the writer took the first message")
        test(client, session)
    } finally {
        mine.close()
    }
}

/** Publishes from inside the server until the stuck subscriber has more than 75 % of its limit pending. */
private fun fill(running: RunningServer, client: Client) {
    val subject = "slow".encodeToByteArray()
    val publish = running.server.publisher()
    var sent = 0
    while (client.out.pending <= client.out.stallAbove) {
        val took = if (sent % 2 == 0) running.server.publishInternal(subject, null, -1, PAYLOAD.encodeToByteArray())
        else publish(subject, null, -1, PAYLOAD.encodeToByteArray())
        assertEquals(1L, took)
        assertTrue(++sent < 100, "no backlog after $sent messages")
    }
    // one more from each of the server's publishers, with the gate up
    running.server.publishInternal(subject, null, -1, PAYLOAD.encodeToByteArray())
    publish(subject, null, -1, PAYLOAD.encodeToByteArray())
}

@Test
fun onlyAClientProducerStalls() = withServer(SMALL_PENDING) { running ->
    withStuckSubscriber(running) { client, session ->
        fill(running, client)
        assertNotNull(client.out.stallGate())
        assertEquals(0L, running.server.stats.stalledClients.load(), "the server's own publishers never wait")

        clientSession(running) {
            pub("slow", PAYLOAD)
            sync()
        }
        assertEquals(1L, running.server.stats.stalledClients.load())
        assertEquals(0L, running.server.stats.slowConsumers.load())

        // the subscriber catches up: the writer's writes end and open the gate
        session.send("PING")
        while (session.readLine() != "PONG") {
        }
        assertTrue(eventually { client.out.stallGate() == null }, "the gate is open again")
    }
}

@Test
fun aProducerThatDeliversToItselfDoesNotStall() = withServer(SMALL_PENDING) { running ->
    withStuckSubscriber(running) { client, session ->
        fill(running, client)
        session.pub("slow", PAYLOAD)
        assertTrue(eventually { client.inCounts().first == 1L }, "its own message is handled")
        assertEquals(0L, running.server.stats.stalledClients.load())
    }
}

@Test
fun noFastProducerStallPutsUpNoGate() = withServer({
    SMALL_PENDING()
    limits { slowConsumer { noFastProducerStall = true } }
}) { running ->
    withStuckSubscriber(running) { client, _ ->
        val subject = "slow".encodeToByteArray()
        repeat(55) { running.server.publishInternal(subject, null, -1, PAYLOAD.encodeToByteArray()) }
        assertTrue(client.out.pending > 48 * 1024)
        // compared with null, because assertNull does not take a channel
        assertTrue(client.out.stallGate() == null, "no gate")
    }
}
