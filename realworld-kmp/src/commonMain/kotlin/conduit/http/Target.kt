package conduit.http

import conduit.golang.decodeGo

/** The target of a request line, taken apart as `url.ParseRequestURI` does; [path] is decoded, [escapedPath] is not. */
class Target private constructor(val path: String, val escapedPath: String, val rawQuery: String) {
    /** The first value of a query parameter, or null; a pair that is badly escaped or has a `;` is left out. */
    fun query(name: String): String? {
        if (rawQuery.count { it == '&' } >= MAX_PARAMETERS) return null
        return rawQuery.splitToSequence('&')
            .filter { it.isNotEmpty() && ';' !in it }
            .firstNotNullOfOrNull { pair ->
                val value = unescape(pair.substringAfter('=', ""), plusIsSpace = true)
                if (value != null && unescape(pair.substringBefore('='), plusIsSpace = true) == name) value else null
            }
    }

    companion object {
        private const val MAX_PARAMETERS = 10_000

        /** Null when the target is not a valid URL: answered with 400. */
        fun parse(target: String): Target? {
            if (target.isEmpty() || target.any { it < ' ' || it == '\u007F' }) return null
            if (target == "*") return Target("*", "*", "")
            val colon = target.indexOfFirst { !(it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "+-.") }
            val absolute = colon > 0 && target[colon] == ':' && target[0].isLetter()
            val rest = (if (absolute) target.substring(colon + 1) else target)
            val beforeQuery = rest.substringBefore('?')
            val rawQuery = rest.substringAfter('?', "")
            if (absolute && beforeQuery.startsWith("//")) {
                val host = beforeQuery.drop(2).substringBefore('/').substringAfterLast('@')
                if (!host.all { isUnreserved(it) || it in "!$&'()*+,;=:[]<>\"" || it > '\u007F' }) return null
            }
            val rawPath = when {
                !absolute -> if (beforeQuery.startsWith('/')) beforeQuery else return null
                beforeQuery.startsWith("//") -> beforeQuery.drop(2).let { if ('/' in it) it.substring(it.indexOf('/')) else "" }
                else -> beforeQuery.takeIf { it.startsWith('/') } ?: ""
            }
            val path = unescapeBytes(rawPath, plusIsSpace = false) ?: return null
            return Target(path.decodeGo(), if (rawPath.all { isAllowedInPath(it) }) rawPath else escape(path), rawQuery)
        }
    }
}

private fun isUnreserved(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-_.~"

private fun isAllowedInPath(c: Char) = isUnreserved(c) || c in "!$&'()*+,;=:@[]%/"

/** `%41` becomes `A`; null when an escape is broken. The bytes are UTF-8. */
fun unescape(text: String, plusIsSpace: Boolean): String? =
    if ('%' !in text && !(plusIsSpace && '+' in text)) text else unescapeBytes(text, plusIsSpace)?.decodeGo()

private fun unescapeBytes(text: String, plusIsSpace: Boolean): ByteArray? {
    val source = text.encodeToByteArray()
    val out = ByteArray(source.size)
    var n = 0
    var i = 0
    while (i < source.size) {
        when (val c = source[i].toInt().toChar()) {
            '%' -> {
                if (i + 2 >= source.size) return null
                out[n++] = ((hex(source[i + 1]) ?: return null) * 16 + (hex(source[i + 2]) ?: return null)).toByte()
                i += 2
            }
            else -> out[n++] = if (c == '+' && plusIsSpace) ' '.code.toByte() else source[i]
        }
        i++
    }
    return out.copyOf(n)
}

private fun hex(b: Byte): Int? = when (val c = b.toInt().toChar()) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> null
}

/** The default escaping of a path, for a target with characters that have to be escaped but are not. */
private fun escape(path: ByteArray): String = buildString {
    for (b in path) {
        val c = (b.toInt() and 0xFF).toChar()
        if (isUnreserved(c) || c in "$&+,/:;=@") append(c) else append('%').append(c.code.toString(16).uppercase().padStart(2, '0'))
    }
}

/** The path without empty, `.` and `..` segments (`path.Clean`), with a trailing slash if it had one. */
fun cleanPath(path: String): String {
    val segments = mutableListOf<String>()
    for (segment in path.split('/')) when (segment) {
        "", "." -> {}
        ".." -> segments.removeLastOrNull()
        else -> segments += segment
    }
    if (segments.isEmpty()) return "/"
    return segments.joinToString("/", prefix = "/", postfix = if (path.endsWith('/')) "/" else "")
}
