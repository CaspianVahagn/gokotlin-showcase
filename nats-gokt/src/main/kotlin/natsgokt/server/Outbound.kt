package natsgokt.server

import go.sync.Mutex
import gokotlin.concurrent.AtomicBoolean
import gokotlin.concurrent.withLock
import natsgokt.protocol.appendErr
import natsgokt.protocol.appendHMsg
import natsgokt.protocol.appendMsg

/**
 * The bytes waiting for one client. Any goroutine appends (a publisher's reader delivering a message, the client's own reader
 * answering a PING); the client's writer takes everything at once ([take]) and writes it with one `write`, so messages that arrive
 * while a write is in flight are coalesced into the next one. Two buffers are swapped, so appending never waits for the network.
 */
class Outbound(
    /** More bytes than this waiting for the writer put up the stall gate: 75 % of maxPending, as nats-server. */
    val stallAbove: Int = Int.MAX_VALUE,
    capacity: Int = 1024,
) {
    private val lock = Mutex()
    private var filling = ByteBuilder(capacity)
    private var spare = ByteBuilder(capacity)
    private val closed = AtomicBoolean()

    /** Holds one wake-up for the writer; a full channel means the writer will look anyway. */
    val wake = Chan<Unit>(1)

    /** Closed once, when the client closes: the writer flushes what is left and ends. */
    val done = Chan<Unit>()

    /**
     * nats-server's stall gate (`stc`): there once more than [stallAbove] bytes wait, closed when the writer has written them. The
     * bytes compared are [pending], those the limit is checked against; the ones in flight in a write are not counted (nats-server
     * counts them), but the gate opens only after the write ([written]), not already when the writer took the buffer.
     */
    private var gate: Chan<Unit>? = null

    /** Messages and bytes queued so far (for monitoring); guarded by [lock]. */
    private var queuedMsgs = 0L
    private var queuedBytes = 0L

    /** Bytes in the buffer now, not yet taken by the writer. */
    val pending: Int get() = lock.withLock { filling.length }

    val isClosed: Boolean get() = closed.load()

    /** Queues `MSG` / `HMSG` for one subscription; the result is the number of bytes now pending, -1 when the client is closed. */
    fun msg(subject: ByteArray, sid: ByteArray, reply: ByteArray?, headerSize: Int, payload: ByteArray): Int {
        if (closed.load()) return -1
        var before = 0
        var after = 0
        lock.withLock {
            before = filling.length
            if (headerSize >= 0) filling.appendHMsg(subject, sid, reply, headerSize, payload) else filling.appendMsg(subject, sid, reply, payload)
            after = filling.length
            queuedMsgs++
            queuedBytes += payload.size
            // under the lock, so that close() cannot miss a gate made after it
            if (after > stallAbove && gate == null && !closed.load()) gate = Chan<Unit>()
        }
        if (before == 0) kick()
        return after
    }

    /** Queues a protocol frame (`+OK`, `PONG`, `INFO ...`). */
    fun frame(bytes: ByteArray) {
        if (closed.load()) return
        val before = lock.withLock { filling.length.also { filling.append(bytes) } }
        if (before == 0) kick()
    }

    /** Queues `-ERR '<text>'`. */
    fun err(text: String) {
        if (closed.load()) return
        val before = lock.withLock { filling.length.also { filling.appendErr(text) } }
        if (before == 0) kick()
    }

    /** Everything queued, for the writer: a buffer it owns until its next [take]. */
    fun take(): ByteBuilder = lock.withLock {
        spare.clear()
        val full = filling
        filling = spare
        spare = full
        full
    }

    /** The gate a producer waits at, or null when this client has caught up. */
    fun stallGate(): Chan<Unit>? = lock.withLock { gate }

    /** The writer has written what it [take]d: the gate opens unless the backlog that came in meanwhile is still too long. */
    fun written() {
        lock.withLock { if (filling.length <= stallAbove) openGate() }
    }

    /** (messages, bytes) queued since the start. */
    fun counts(): Pair<Long, Long> = lock.withLock { Pair(queuedMsgs, queuedBytes) }

    /** Ends the outbound side once: later appends are dropped, the writer flushes and stops. False when it was closed already. */
    fun close(): Boolean {
        if (!closed.compareAndSwap(false, true)) return false
        lock.withLock { openGate() }
        done.close()
        return true
    }

    /** Ends the outbound side at once and drops what is queued (a slow consumer); false when it was closed already. */
    fun abort(): Boolean {
        if (!closed.compareAndSwap(false, true)) return false
        lock.withLock {
            filling.clear()
            openGate()
        }
        done.close()
        return true
    }

    /** Lets every waiting producer go on; the caller holds [lock]. */
    private fun openGate() {
        gate?.close()
        gate = null
    }

    private fun kick() {
        select {
            onSend(wake, Unit) {}
            default {}
        }
    }
}
