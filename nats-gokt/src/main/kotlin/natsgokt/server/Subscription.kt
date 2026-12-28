package natsgokt.server

import go.math.rand.v2.intN
import gokotlin.concurrent.AtomicLong
import natsgokt.subject.MatchResult

/**
 * One `SUB` of one client. [sid] is a copy of the client's bytes, written back as they came in every `MSG`. [filtered]: a wildcard
 * subscription of a client with subscribe deny rules, whose messages are checked against them one by one.
 */
class Subscription(val client: Client, val subject: String, val queue: String?, val sid: ByteArray, val filtered: Boolean = false) {
    /** Messages handed to the client so far. */
    val delivered = AtomicLong()

    /** `UNSUB <sid> <max>`: the subscription ends after this many messages; 0 means no limit. */
    val max = AtomicLong()

    /** Claims the next delivery: its number, or -1 when the subscription has had its [max] messages already. */
    fun claim(): Long {
        val n = delivered.add(1)
        val limit = max.load()
        return if (limit > 0 && n > limit) -1 else n
    }

    val sidText: String get() = sid.decodeToString()
}

/**
 * nats-server's routing of one message: every plain subscription, then one member per queue group, picked at random (the next
 * one when the picked one cannot take it). [deliver] says whether the subscription took the message; the result is how many did.
 */
inline fun MatchResult<Subscription>.deliverEach(deliver: (Subscription) -> Boolean): Long {
    var delivered = 0L
    for (sub in plain) if (deliver(sub)) delivered++
    for (group in queues) {
        val members = group.members
        val first = intN(members.size)
        for (i in members.indices) if (deliver(members[(first + i) % members.size])) {
            delivered++
            break
        }
    }
    return delivered
}
