package mqqt.topic

/** The prefix of a shared subscription, `$share/<group>/<filter>` (MQTT 5 section 4.8.2; mochi-mqtt accepts it on 3.1.1 too). */
const val SHARE_PREFIX = "\$share/"

/**
 * A topic name of a PUBLISH ([MQTT-4.7.1-1]: no wildcards, [MQTT-4.7.3-1]: at least one character). Wrapping the string costs
 * nothing at run time (a Go named string type); it says "this one was validated".
 */
@JvmInline
value class TopicName private constructor(val value: String) {
    /**
     * Whether the name is the broker's own ([MQTT-4.7.2-1] is about every `$` name, only `$SYS` is reserved for the server):
     * a prefix in any case, as mochi-mqtt tests it. The first test keeps the publish path at one byte for every other topic.
     */
    val isSystem: Boolean get() = value.startsWith('$') && value.startsWith("\$SYS", ignoreCase = true)

    companion object {
        /** The validated name, or `null` for a name that a PUBLISH must not carry. */
        fun of(s: String): TopicName? = if (s.isValidTopicName()) TopicName(s) else null
    }
}

fun String.isValidTopicName(): Boolean = isNotEmpty() && indexOf('+') < 0 && indexOf('#') < 0

/** A validated topic filter, with the share group of a `$share/<group>/<filter>` subscription split off. */
class TopicFilter private constructor(
    /** The filter as the client wrote it (`$share/g/a/+` included): the key of the subscription in the session. */
    val raw: String,
    /** The filter that is matched against topic names (`a/+`). */
    val filter: String,
    /** The share group, or `null` for an ordinary subscription. */
    val shareGroup: String?,
) {
    val isShared: Boolean get() = shareGroup != null
    val hasWildcards: Boolean get() = filter.indexOf('+') >= 0 || filter.indexOf('#') >= 0

    override fun toString(): String = raw

    companion object {
        /** Parses and validates [s]; `null` for an invalid filter ([MQTT-4.7.1-2], [MQTT-4.7.1-3], [MQTT-4.8.2-1], [MQTT-4.8.2-2]). */
        fun parse(s: String): TopicFilter? {
            if (!s.startsWith(SHARE_PREFIX)) return if (s.isValidFilter()) TopicFilter(s, s, null) else null
            val slash = s.indexOf('/', SHARE_PREFIX.length)
            if (slash < 0) return null
            val group = s.substring(SHARE_PREFIX.length, slash)
            val filter = s.substring(slash + 1)
            if (group.isEmpty() || group.indexOf('+') >= 0 || group.indexOf('#') >= 0 || !filter.isValidFilter()) return null
            return TopicFilter(s, filter, group)
        }
    }
}

/** `+` takes a whole level, `#` a whole last level. */
fun String.isValidFilter(): Boolean {
    if (isEmpty()) return false
    var start = 0
    while (true) {
        val slash = indexOf('/', start)
        val end = if (slash < 0) length else slash
        val level = substring(start, end)
        if (level.length > 1 && (level.indexOf('+') >= 0 || level.indexOf('#') >= 0)) return false
        if (level == "#" && slash >= 0) return false
        if (slash < 0) return true
        start = slash + 1
    }
}

/** Whether [filter] matches [topic] (a single check, for the ACL and the hooks; the trie does the bulk matching). */
fun matches(filter: String, topic: String): Boolean {
    if (topic.startsWith('$') && (filter.startsWith('+') || filter.startsWith('#'))) return false // [MQTT-4.7.2-1]
    var f = 0
    var t = 0
    while (true) {
        val fs = filter.indexOf('/', f)
        val fe = if (fs < 0) filter.length else fs
        val fl = filter.substring(f, fe)
        if (fl == "#") return true
        val ts = topic.indexOf('/', t)
        val te = if (ts < 0) topic.length else ts
        if (fl != "+" && fl != topic.substring(t, te)) return false
        if (fs < 0 || ts < 0) {
            // both end here, or the filter goes on with a last "#" that also matches the parent level ("a/#" matches "a")
            return (fs < 0 && ts < 0) || (ts < 0 && filter.substring(fs + 1) == "#")
        }
        f = fs + 1
        t = ts + 1
    }
}
