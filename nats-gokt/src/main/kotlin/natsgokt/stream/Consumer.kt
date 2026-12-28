package natsgokt.stream

import go.sync.Mutex
import gokotlin.concurrent.withLock
import natsgokt.config.ConsumerConfig

/** One message to hand out: its sequence and how often it has been delivered, this time included. */
class Delivery(val seq: Long, val deliveries: Int)

/** What a reply on the ack subject says (`+ACK` or empty, `-NAK`, `+TERM`). */
enum class AckKind { Ack, Nak, Term }

/**
 * A durable consumer of [stream]: hands out the committed messages from [nextSeq] on, at most maxInFlight unacknowledged at a time,
 * and hands a message out again when its ack wait passed or it was nak'ed, up to maxDeliver times. The position (next sequence,
 * ack floor, the acks above the floor) is stored; the delivery counts and deadlines are in memory only.
 */
class Consumer(val stream: Stream, val config: ConsumerConfig, nextSeq: Long, ackFloor: Long, acked: List<Long>) {
    val name: String get() = config.name

    private val lock = Mutex()
    private var nextSeq = nextSeq
    private var ackFloor = ackFloor
    private val acked = HashSet<Long>()
    private val pending = HashMap<Long, Pending>()

    private class Pending(var deliveries: Int, var deadline: Long)

    init {
        this.acked.addAll(acked)
        // handed out before a restart and not acknowledged: due again at once
        for (seq in ackFloor + 1 until nextSeq) if (seq !in this.acked) pending[seq] = Pending(1, 0)
    }

    /** `$GS.ACK.<stream>.<consumer>.<seq>.<deliveries>`: the reply subject of a delivered message. */
    fun ackSubject(d: Delivery): ByteArray = "$ACK_PREFIX${stream.name}.$name.${d.seq}.${d.deliveries}".encodeToByteArray()

    /** Up to [max] messages to deliver now ([now] in Unix nanos): due redeliveries first, oldest first, then new ones. */
    fun take(max: Int, now: Long): List<Delivery> = lock.withLock {
        val out = mutableListOf<Delivery>()
        for (seq in pending.keys.sorted()) {
            if (out.size >= max) break
            val p = pending.getValue(seq)
            if (p.deadline > now) continue
            if (p.deliveries >= config.maxDeliver) {
                // delivered maxDeliver times without an ack: given up, like a +TERM
                pending.remove(seq)
                markAcked(seq)
                continue
            }
            p.deliveries++
            p.deadline = now + config.ackWait.toLong()
            out.add(Delivery(seq, p.deliveries))
        }
        val committed = stream.committedSeq.load()
        while (out.size < max && pending.size < config.maxInFlight && nextSeq <= committed) {
            val seq = nextSeq++
            if (seq in acked) continue
            pending[seq] = Pending(1, now + config.ackWait.toLong())
            out.add(Delivery(seq, 1))
        }
        out
    }

    /** Applies an ack reply; true when it changed the stored state (an ack or a term of a message in flight). */
    fun ack(seq: Long, kind: AckKind): Boolean = lock.withLock {
        val p = pending[seq] ?: return@withLock false
        when (kind) {
            AckKind.Nak -> {
                p.deadline = 0
                false
            }
            AckKind.Ack, AckKind.Term -> {
                pending.remove(seq)
                markAcked(seq)
                true
            }
        }
    }

    /** A message that is gone from the stream (retention) counts as acknowledged. */
    fun forget(seq: Long) {
        lock.withLock {
            pending.remove(seq)
            markAcked(seq)
        }
    }

    private fun markAcked(seq: Long) {
        if (seq <= ackFloor) return
        acked.add(seq)
        while (acked.remove(ackFloor + 1)) ackFloor++
    }

    /** (next sequence, ack floor) for the store. */
    fun position(): Pair<Long, Long> = lock.withLock { Pair(nextSeq, ackFloor) }

    /** Messages handed out and not acknowledged yet. */
    val inFlight: Int get() = lock.withLock { pending.size }

    /** Whether a new message or a due redelivery could be handed out now. */
    fun hasWork(now: Long): Boolean = lock.withLock {
        (pending.size < config.maxInFlight && nextSeq <= stream.committedSeq.load()) || pending.values.any { it.deadline <= now }
    }
}
