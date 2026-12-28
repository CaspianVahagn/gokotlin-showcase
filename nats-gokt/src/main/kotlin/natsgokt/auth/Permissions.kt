package natsgokt.auth

import go.strconv.quote
import natsgokt.config.Permissions
import natsgokt.config.SubjectRules
import natsgokt.subject.subjectMatches

/**
 * True when every subject that [filter] matches is matched by [pattern] too: `foo.>` covers `foo.*` and `foo.bar`, `foo.*` does
 * not cover `foo.>` (nats-server's `MatchFilter`). For a literal [filter] this is plain matching.
 */
fun covers(pattern: String, filter: String): Boolean {
    val p = pattern.split('.')
    val f = filter.split('.')
    for (i in p.indices) {
        if (i >= f.size) return false
        when (p[i]) {
            ">" -> return true
            "*" -> if (f[i] == ">") return false
            else -> if (p[i] != f[i]) return false
        }
    }
    return p.size == f.size
}

/** One direction (publish or subscribe) of a user's [SubjectRules]: allowed when no allow rule is given or one covers the subject, and no deny rule covers it. */
class SubjectPolicy(private val rules: SubjectRules) {
    private val denyBytes = rules.deny.map { it.encodeToByteArray() }

    val hasDeny: Boolean get() = rules.deny.isNotEmpty()

    fun permits(subject: String): Boolean =
        (rules.allow.isEmpty() || rules.allow.any { covers(it, subject) }) && rules.deny.none { covers(it, subject) }

    /** A message on [literal] that a wildcard subscription would get but a deny rule forbids (checked at delivery, as nats-server). */
    fun deniesMessage(literal: ByteArray): Boolean = denyBytes.any { subjectMatches(it, literal) }
}

/** The publish and subscribe policies of one connection, with a cache of publish decisions (the hot path). */
class ClientPermissions(permissions: Permissions) {
    val publish = SubjectPolicy(permissions.publish)
    val subscribe = SubjectPolicy(permissions.subscribe)
    private val publishCache = HashMap<String, Boolean>()

    /** Only the client's reader calls this: the cache has no lock. */
    fun canPublish(subject: ByteArray): Boolean {
        publishCache[subject.unsafeString()]?.let { return it }
        val text = subject.decodeToString()
        val allowed = publish.permits(text)
        if (publishCache.size >= MAX_CACHED) publishCache.clear()
        publishCache[text] = allowed
        return allowed
    }

    fun canSubscribe(subject: String): Boolean = subscribe.permits(subject)

    companion object {
        private const val MAX_CACHED = 1024

        /** null for a connection without rules: no check at all. */
        fun of(permissions: Permissions): ClientPermissions? =
            if (permissions == Permissions()) null else ClientPermissions(permissions)
    }
}

/** nats-server's texts (Go `%q` quoting through `strconv.Quote`). */
fun publishViolation(subject: ByteArray): String = "Permissions Violation for Publish to ${quote(subject.decodeToString())}"

fun subscribeViolation(subject: String, queue: String?): String =
    if (queue == null) "Permissions Violation for Subscription to ${quote(subject)}"
    else "Permissions Violation for Subscription to ${quote(subject)} using queue ${quote(queue)}"
