package mqqt.topic

import go.sync.RWMutex
import gokotlin.concurrent.withLock
import gokotlin.concurrent.withRLock

private class RetainedNode<M : Any> {
    val children = mutableMapOf<String, RetainedNode<M>>()
    var message: M? = null

    val isEmpty: Boolean get() = message == null && children.isEmpty()

    /** The children in name order, so that a subscribe delivers retained messages in the same order on every run. */
    fun sortedChildren(): List<Map.Entry<String, RetainedNode<M>>> = children.entries.sortedBy { it.key }
}

/**
 * The retained messages by topic: a tree of topic levels, so that a filter visits only the topics it can match.
 * Readers (subscribes) share the read lock, a retained PUBLISH takes the write lock.
 */
class RetainedTree<M : Any> {
    private val lock = RWMutex()
    private val root = RetainedNode<M>()
    private var count = 0

    val size: Int get() = lock.withRLock { count }

    /** Stores [message] for [topic], or clears it when [message] is `null` ([MQTT-3.3.1-10], [MQTT-3.3.1-11]). */
    fun set(topic: String, message: M?) {
        lock.withLock {
            if (message == null) {
                if (clear(root, topic, 0)) count--
            } else {
                var node = root
                topic.forEachLevel { level -> node = node.children.getOrPut(level) { RetainedNode() } }
                if (node.message == null) count++
                node.message = message
            }
        }
    }

    fun get(topic: String): M? = lock.withRLock {
        var node: RetainedNode<M>? = root
        topic.forEachLevel { level -> node = node?.children?.get(level) }
        node?.message
    }

    private fun clear(node: RetainedNode<M>, topic: String, from: Int): Boolean {
        if (from > topic.length) {
            val had = node.message != null
            node.message = null
            return had
        }
        val slash = topic.indexOf('/', from)
        val level = topic.substring(from, if (slash < 0) topic.length else slash)
        val child = node.children[level] ?: return false
        val cleared = clear(child, topic, if (slash < 0) topic.length + 1 else slash + 1)
        if (child.isEmpty) node.children.remove(level)
        return cleared
    }

    /** Appends the retained messages whose topic [filter] matches to [out], in topic order. */
    fun matching(filter: String, out: MutableList<M>) {
        lock.withRLock { walk(root, filter, 0, true, out) }
    }

    /** Every retained message, in topic order (for the store and the stats). */
    fun all(): List<M> {
        val out = mutableListOf<M>()
        lock.withRLock { collect(root, false, out) }
        return out
    }

    private fun walk(node: RetainedNode<M>, filter: String, from: Int, first: Boolean, out: MutableList<M>) {
        if (from > filter.length) {
            node.message?.let { out.add(it) }
            return
        }
        val slash = filter.indexOf('/', from)
        val level = filter.substring(from, if (slash < 0) filter.length else slash)
        val next = if (slash < 0) filter.length + 1 else slash + 1
        when (level) {
            "#" -> {
                node.message?.takeIf { !first }?.let { out.add(it) } // "a/#" matches "a"; the root itself is no topic
                for ((name, child) in node.sortedChildren()) {
                    if (first && name.startsWith('$')) continue // [MQTT-4.7.2-1]
                    collect(child, true, out)
                }
            }
            "+" -> for ((name, child) in node.sortedChildren()) {
                if (first && name.startsWith('$')) continue
                walk(child, filter, next, false, out)
            }
            else -> node.children[level]?.let { walk(it, filter, next, false, out) }
        }
    }

    private fun collect(node: RetainedNode<M>, withSelf: Boolean, out: MutableList<M>) {
        if (withSelf) node.message?.let { out.add(it) }
        for ((_, child) in node.sortedChildren()) collect(child, true, out)
    }
}
