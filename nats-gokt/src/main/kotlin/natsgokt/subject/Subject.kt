package natsgokt.subject

/** The token separator and the two wildcards of a subject, as bytes (the hot path never makes a String of a subject). */
const val DOT: Byte = 0x2E
const val STAR: Byte = 0x2A
const val GT: Byte = 0x3E

/**
 * A subject as text, validated when it is made: configuration, permissions, stream filters and monitoring use it.
 * The wire path keeps subjects as `ByteArray` views of the read buffer and uses the `ByteArray` checks below.
 */
value class Subject(val text: String) {
    init {
        require(text.unsafeBytes().isValidSubject()) { "invalid subject '$text'" }
    }

    val isLiteral: Boolean get() = text.unsafeBytes().isValidLiteralSubject()

    /** True when the literal subject [literal] is one of the subjects this filter (wildcards allowed) stands for. */
    fun matches(literal: String): Boolean = subjectMatches(text.unsafeBytes(), literal.unsafeBytes())

    override fun toString(): String = text
}

/** Calls [block] with the bounds of every `.`-separated token of [subject], left to right; an empty subject has one empty token. */
inline fun forEachToken(subject: ByteArray, block: (start: Int, end: Int) -> Unit) {
    var start = 0
    while (true) {
        val dot = subject.view(start).indexOf(DOT)
        if (dot < 0) {
            block(start, subject.size)
            return
        }
        block(start, start + dot)
        start += dot + 1
    }
}

/** A subject a client may subscribe to: no empty token, `>` only as the last token (nats-server's sublist insert rule). */
fun ByteArray.isValidSubject(): Boolean {
    if (isEmpty()) return false
    var sawFullWildcard = false
    forEachToken(this) { start, end ->
        if (end == start || sawFullWildcard) return false
        if (end - start == 1 && this[start] == GT) sawFullWildcard = true
    }
    return true
}

/** A subject a client may publish to in pedantic mode: valid and without wildcard tokens. */
fun ByteArray.isValidLiteralSubject(): Boolean {
    if (isEmpty()) return false
    forEachToken(this) { start, end ->
        if (end == start) return false
        if (end - start == 1 && (this[start] == STAR || this[start] == GT)) return false
    }
    return true
}

/** True when [filter] (wildcards allowed) matches the [literal] subject token by token. */
fun subjectMatches(filter: ByteArray, literal: ByteArray): Boolean {
    var f = 0
    var l = 0
    while (true) {
        val fEnd = filter.tokenEnd(f)
        val lEnd = literal.tokenEnd(l)
        val wildcard = fEnd - f == 1
        if (wildcard && filter[f] == GT) return l < literal.size
        if (!(wildcard && filter[f] == STAR) && !filter.view(f, fEnd).contentEquals(literal.view(l, lEnd))) return false
        val fLast = fEnd == filter.size
        val lLast = lEnd == literal.size
        if (fLast || lLast) return fLast && lLast
        f = fEnd + 1
        l = lEnd + 1
    }
}

/** True for `""`, `a..b`, `.a`, `a.`: such a subject matches no subscription. */
fun ByteArray.hasEmptyToken(): Boolean {
    forEachToken(this) { start, end -> if (end == start) return true }
    return false
}

/** The end of the token that starts at [start]: the next `.` or the end of the subject. */
fun ByteArray.tokenEnd(start: Int): Int {
    val dot = view(start).indexOf(DOT)
    return if (dot < 0) size else start + dot
}
