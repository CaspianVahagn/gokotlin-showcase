package natsgokt.subject

import go.sync.RWMutex
import gokotlin.concurrent.AtomicLong
import gokotlin.concurrent.withLock
import gokotlin.concurrent.withRLock

/** The members of one queue group that a publish matched; the server delivers to one of them. */
class QueueMatch<S : Any>(val name: String, val members: List<S>)

/** What a publish to one subject reaches: the plain subscriptions in nats-server's order, then one entry per queue group. */
class MatchResult<S : Any>(val plain: List<S>, val queues: List<QueueMatch<S>>) {
    val isEmpty: Boolean get() = plain.isEmpty() && queues.isEmpty()
}

/**
 * The subscription trie: one level per subject token, with a literal map, a `*` node and a `>` node per level, as nats-server's
 * sublist. [S] is what the caller subscribes (the server stores its subscription objects). Readers ([match]) run in parallel
 * under the read lock; [insert] and [remove] take the write lock and bump [generation], which [MatchCache] watches.
 */
class Sublist<S : Any> {
    private val lock = RWMutex()
    private val root = Level<S>()
    private val gen = AtomicLong()
    private val subs = AtomicLong()

    /** Changes with every insert and remove; a cached [MatchResult] of an older generation may be stale. */
    val generation: Long get() = gen.load()

    /** Number of subscriptions in the trie. */
    val count: Long get() = subs.load()

    /** Adds [value] for [subject] (and [queue], if any). False when the subject is not a valid subscription subject. */
    fun insert(subject: String, queue: String?, value: S): Boolean {
        val bytes = subject.unsafeBytes()
        if (!bytes.isValidSubject()) return false
        lock.withLock {
            var level = root
            var leaf = root.child(subject, 0, bytes.tokenEnd(0))
            var end = bytes.tokenEnd(0)
            while (end < bytes.size) {
                level = leaf.next ?: Level<S>().also { leaf.next = it }
                val start = end + 1
                end = bytes.tokenEnd(start)
                leaf = level.child(subject, start, end)
            }
            if (queue == null) leaf.plain.add(value) else leaf.queueGroup(queue).members.add(value)
            gen.add(1)
            subs.add(1)
        }
        return true
    }

    /** Removes [value] that was inserted for [subject] and [queue]; empty nodes are pruned. False when it was not there. */
    fun remove(subject: String, queue: String?, value: S): Boolean {
        val removed = lock.withLock { root.remove(subject.unsafeBytes(), 0, queue, value) }
        if (removed) {
            gen.add(1)
            subs.add(-1)
        }
        return removed
    }

    /** The subscriptions that a publish to the literal [subject] reaches (a subject with an empty token reaches nothing). */
    fun match(subject: ByteArray): MatchResult<S> {
        if (subject.hasEmptyToken()) return MatchResult(emptyList(), emptyList())
        val plain = mutableListOf<S>()
        val queues = mutableListOf<QueueMatch<S>>()
        lock.withRLock { matchLevel(root, subject, 0, plain, queues) }
        return MatchResult(plain, queues)
    }

    /** Every subscription with its subject, for monitoring (`/subsz`); not on the hot path. */
    fun forEach(block: (subject: String, queue: String?, value: S) -> Unit) {
        lock.withRLock { root.walk("", block) }
    }
}

private class Level<S : Any> {
    val literals = HashMap<String, Node<S>>()
    var star: Node<S>? = null
    var full: Node<S>? = null

    val isEmpty: Boolean get() = literals.isEmpty() && star == null && full == null

    /** The node of the token `subject[start, end)`, made when missing. */
    fun child(subject: String, start: Int, end: Int): Node<S> {
        if (end - start == 1) {
            when (subject[start]) {
                '*' -> return star ?: Node<S>().also { star = it }
                '>' -> return full ?: Node<S>().also { full = it }
                else -> {}
            }
        }
        val token = subject.substring(start, end)
        return literals.getOrPut(token) { Node() }
    }

    fun remove(subject: ByteArray, start: Int, queue: String?, value: S): Boolean {
        val end = subject.tokenEnd(start)
        val wildcard = end - start == 1
        val node = when {
            wildcard && subject[start] == STAR -> star
            wildcard && subject[start] == GT -> full
            else -> literals[subject.unsafeString(start, end)]
        } ?: return false
        val removed = if (end == subject.size) node.removeValue(queue, value) else node.next?.remove(subject, end + 1, queue, value) ?: false
        if (removed) {
            if (node.next?.isEmpty == true) node.next = null
            if (node.isEmpty) {
                when {
                    node === star -> star = null
                    node === full -> full = null
                    else -> literals.remove(subject.decodeToString(start, end))
                }
            }
        }
        return removed
    }

    fun walk(prefix: String, block: (subject: String, queue: String?, value: S) -> Unit) {
        for ((token, node) in literals) node.walk(prefix + token, block)
        star?.walk("$prefix*", block)
        full?.walk("$prefix>", block)
    }
}

private class Node<S : Any> {
    var next: Level<S>? = null
    val plain = mutableListOf<S>()
    val queues = mutableListOf<QueueGroup<S>>()

    val isEmpty: Boolean get() = plain.isEmpty() && queues.isEmpty() && next == null

    fun queueGroup(name: String): QueueGroup<S> = queues.find { it.name == name } ?: QueueGroup<S>(name).also { queues.add(it) }

    fun removeValue(queue: String?, value: S): Boolean {
        if (queue == null) return plain.removeIdentity(value)
        val group = queues.find { it.name == queue } ?: return false
        if (!group.members.removeIdentity(value)) return false
        if (group.members.isEmpty()) queues.remove(group)
        return true
    }

    fun walk(subject: String, block: (subject: String, queue: String?, value: S) -> Unit) {
        for (s in plain) block(subject, null, s)
        for (q in queues) for (s in q.members) block(subject, q.name, s)
        next?.walk("$subject.", block)
    }
}

private class QueueGroup<S : Any>(val name: String) {
    val members = mutableListOf<S>()
}

private fun <S : Any> MutableList<S>.removeIdentity(value: S): Boolean {
    val i = indexOfFirst { it === value }
    if (i < 0) return false
    removeAt(i)
    return true
}

/**
 * nats-server's `matchLevel`, token by token over the bytes: at each level the `>` node matches the rest, the `*` node recurses
 * one token on, then the literal node is followed. The order of the results is nats-server's.
 */
private fun <S : Any> matchLevel(top: Level<S>, subject: ByteArray, from: Int, plain: MutableList<S>, queues: MutableList<QueueMatch<S>>) {
    var level: Level<S>? = top
    var start = from
    var star: Node<S>? = null
    var node: Node<S>? = null
    while (true) {
        val current = level ?: return
        val end = subject.tokenEnd(start)
        current.full?.collect(plain, queues)
        star = current.star
        if (star != null && end < subject.size) star.next?.let { matchLevel(it, subject, end + 1, plain, queues) }
        node = current.literals[subject.unsafeString(start, end)]
        if (end == subject.size) break
        level = node?.next
        start = end + 1
    }
    node?.collect(plain, queues)
    star?.collect(plain, queues)
}

private fun <S : Any> Node<S>.collect(plain: MutableList<S>, queues: MutableList<QueueMatch<S>>) {
    plain.addAll(this.plain)
    for (q in this.queues) {
        val i = queues.indexOfFirst { it.name == q.name }
        if (i < 0) queues.add(QueueMatch(q.name, q.members.toList())) else queues[i] = QueueMatch(q.name, queues[i].members + q.members)
    }
}

/**
 * A per-connection cache of match results, keyed by subject, valid for one [Sublist.generation] (nats-server keeps a similar
 * per-client cache). Not thread safe: one reader goroutine owns it, so the hot path takes no lock on a hit.
 */
class MatchCache<S : Any>(private val sublist: Sublist<S>, private val maxSize: Int = 1024) {
    private val entries = HashMap<String, MatchResult<S>>()
    private var gen = -1L

    fun match(subject: ByteArray): MatchResult<S> {
        val now = sublist.generation
        if (now != gen) {
            entries.clear()
            gen = now
        }
        entries[subject.unsafeString()]?.let { return it }
        val result = sublist.match(subject)
        if (entries.size >= maxSize) entries.clear()
        entries[subject.decodeToString()] = result
        return result
    }
}
