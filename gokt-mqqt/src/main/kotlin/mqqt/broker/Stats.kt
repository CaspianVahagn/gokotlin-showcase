package mqqt.broker

import go.time.now
import gokotlin.concurrent.AtomicLong

/** The broker's counters: atomics, written by every client goroutine without a lock (`$SYS` and `/stats` read them). */
class Stats {
    val startedAt: Long = now().unix()
    val clientsConnected = AtomicLong()
    val clientsMaximum = AtomicLong()
    val clientsTotal = AtomicLong()
    val messagesReceived = AtomicLong()
    val messagesSent = AtomicLong()
    val messagesDropped = AtomicLong()
    val packetsReceived = AtomicLong()
    val packetsSent = AtomicLong()
    val bytesReceived = AtomicLong()
    val bytesSent = AtomicLong()
    val slowDisconnects = AtomicLong()
    val hookFailures = AtomicLong()

    fun connected() {
        clientsTotal.add(1)
        val n = clientsConnected.add(1)
        while (true) {
            val max = clientsMaximum.load()
            if (n <= max || clientsMaximum.compareAndSwap(max, n)) return
        }
    }

    val uptimeSeconds: Long get() = now().unix() - startedAt
}
