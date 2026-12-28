package mqqt.topic

import go.sync.RWMutex
import gokotlin.concurrent.AtomicLong
import gokotlin.concurrent.withLock
import gokotlin.concurrent.withRLock
import mqqt.codec.Qos
import mqqt.codec.SubscriptionRequest

/** One subscription of one client: what the trie stores and what a match returns. */
class Subscription<S>(
    val subscriber: S,
    val clientId: String,
    val filter: TopicFilter,
    val options: SubscriptionRequest,
    /** The MQTT 5 subscription identifier ([MQTT-3.8.2-1]), `null` when none was given. */
    val identifier: Int? = null,
) {
    val qos: Qos get() = options.qos
}

/** The members of one share group at one filter; a message goes to one of them, round robin. */
private class ShareGroup<S> {
    val members = mutableListOf<Subscription<S>>()
    val next = AtomicLong()

    fun pick(): Subscription<S> = members[(next.add(1) % members.size).toInt()]
}

private class Node<S> {
    val children = mutableMapOf<String, Node<S>>()
    val subscribers = mutableMapOf<String, Subscription<S>>()
    val groups = mutableMapOf<String, ShareGroup<S>>()

    val isEmpty: Boolean get() = children.isEmpty() && subscribers.isEmpty() && groups.isEmpty()

    fun addTo(out: MutableList<Subscription<S>>) {
        for (s in subscribers.values) out.add(s)
        for (g in groups.values) out.add(g.pick())
    }
}

/**
 * The subscriptions of the broker as a trie of topic levels. Many publishers match at once under the read lock;
 * subscribe and unsubscribe take the write lock. Shared subscriptions sit at their filter's node, one [ShareGroup] per group name.
 */
class SubscriptionTrie<S> {
    private val lock = RWMutex()
    private val root = Node<S>()
    private val total = AtomicLong()

    /** The number of subscriptions (shared members included). */
    val size: Long get() = total.load()

    /** Adds or replaces ([MQTT-3.8.4-3]) the subscription of `sub.clientId` to `sub.filter`; `true` when it is new. */
    fun subscribe(sub: Subscription<S>): Boolean = lock.withLock {
        var node = root
        sub.filter.filter.forEachLevel { level -> node = node.children.getOrPut(level) { Node() } }
        val group = sub.filter.shareGroup
        val added = if (group == null) {
            node.subscribers.put(sub.clientId, sub) == null
        } else {
            val members = node.groups.getOrPut(group) { ShareGroup() }.members
            val at = members.indexOfFirst { it.clientId == sub.clientId }
            if (at >= 0) members[at] = sub else members.add(sub)
            at < 0
        }
        if (added) total.add(1)
        added
    }

    /** Removes the subscription of [clientId] to [filter]; `true` when there was one. Empty nodes are pruned. */
    fun unsubscribe(clientId: String, filter: TopicFilter): Boolean = lock.withLock {
        val removed = remove(root, filter.filter, 0, clientId, filter.shareGroup)
        if (removed) total.add(-1)
        removed
    }

    private fun remove(node: Node<S>, filter: String, from: Int, clientId: String, group: String?): Boolean {
        if (from > filter.length) {
            if (group == null) return node.subscribers.remove(clientId) != null
            val g = node.groups[group] ?: return false
            val removed = g.members.removeAll { it.clientId == clientId }
            if (g.members.isEmpty()) node.groups.remove(group)
            return removed
        }
        val slash = filter.indexOf('/', from)
        val end = if (slash < 0) filter.length else slash
        val level = filter.substring(from, end)
        val child = node.children[level] ?: return false
        val removed = remove(child, filter, if (slash < 0) filter.length + 1 else slash + 1, clientId, group)
        if (child.isEmpty) node.children.remove(level)
        return removed
    }

    /**
     * Appends the subscriptions that match [topic] to [out] (one member per share group). A client with overlapping
     * subscriptions appears once per matching filter; the broker merges them.
     */
    fun match(topic: String, out: MutableList<Subscription<S>>) {
        lock.withRLock { walk(root, topic, 0, out) }
    }

    private fun walk(node: Node<S>, topic: String, from: Int, out: MutableList<Subscription<S>>) {
        if (from > topic.length) {
            node.addTo(out)
            node.children["#"]?.addTo(out) // "a/#" matches "a" too
            return
        }
        val slash = topic.indexOf('/', from)
        val end = if (slash < 0) topic.length else slash
        val next = if (slash < 0) topic.length + 1 else slash + 1
        node.children[topic.substring(from, end)]?.let { walk(it, topic, next, out) }
        if (from == 0 && topic.startsWith('$')) return // [MQTT-4.7.2-1]: no wildcard at the first level matches a $ topic
        node.children["+"]?.let { walk(it, topic, next, out) }
        node.children["#"]?.addTo(out)
    }
}

/** Calls [block] with every level of a topic or filter, in order ("a//b" has the levels "a", "", "b"). */
inline fun String.forEachLevel(block: (String) -> Unit) {
    var start = 0
    while (true) {
        val slash = indexOf('/', start)
        if (slash < 0) {
            block(substring(start))
            return
        }
        block(substring(start, slash))
        start = slash + 1
    }
}
