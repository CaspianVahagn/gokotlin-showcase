package conduit.golang

/** The character of a decoded UTF-8 sequence and its length in bytes; [REPLACEMENT] with length 1 stands for an invalid byte. */
internal class Rune(val code: Int, val size: Int)

internal const val REPLACEMENT = 0xFFFD

/** Decodes one character at [at] as Go's `utf8.DecodeRune` does: an invalid sequence is one invalid byte. */
internal fun runeAt(bytes: ByteArray, at: Int, end: Int = bytes.size): Rune {
    val first = bytes[at].toInt() and 0xFF
    if (first < 0x80) return Rune(first, 1)
    val size = sequenceLength(first)
    if (size == 0 || at + size > end) return Rune(REPLACEMENT, 1)
    var code = first and (0xFF shr (size + 1))
    for (i in 1 until size) {
        val next = bytes[at + i].toInt() and 0xFF
        if (!isContinuation(first, i, next)) return Rune(REPLACEMENT, 1)
        code = (code shl 6) or (next and 0x3F)
    }
    return Rune(code, size)
}

/** Whether the bytes at [at] are the start of a valid character that the end of the data cuts off (`!utf8.FullRune`). */
internal fun isCutOff(bytes: ByteArray, at: Int, end: Int = bytes.size): Boolean {
    val first = bytes[at].toInt() and 0xFF
    val size = sequenceLength(first)
    if (at + size <= end) return false
    return (1 until end - at).all { isContinuation(first, it, bytes[at + it].toInt() and 0xFF) }
}

private fun sequenceLength(first: Int): Int = when (first) {
    in 0xC2..0xDF -> 2
    in 0xE0..0xEF -> 3
    in 0xF0..0xF4 -> 4
    else -> 0
}

/** The second byte has a smaller range after some first bytes: no overlong forms, no surrogates, nothing above U+10FFFF. */
private fun isContinuation(first: Int, index: Int, byte: Int): Boolean = when {
    index != 1 -> byte in 0x80..0xBF
    first == 0xE0 -> byte in 0xA0..0xBF
    first == 0xED -> byte in 0x80..0x9F
    first == 0xF0 -> byte in 0x90..0xBF
    first == 0xF4 -> byte in 0x80..0x8F
    else -> byte in 0x80..0xBF
}

/** The text of UTF-8 bytes; every invalid byte becomes one U+FFFD, where `decodeToString` may join several into one. */
internal fun ByteArray.decodeGo(start: Int = 0, end: Int = size): String {
    if ((start until end).all { this[it] >= 0 }) return decodeToString(start, end)
    return buildString(end - start) {
        var i = start
        while (i < end) {
            val rune = runeAt(this@decodeGo, i, end)
            appendRune(rune.code)
            i += rune.size
        }
    }
}

internal fun StringBuilder.appendRune(code: Int) {
    if (code < 0x10000) {
        append(code.toChar())
    } else {
        append(((code - 0x10000) shr 10 or 0xD800).toChar())
        append(((code - 0x10000) and 0x3FF or 0xDC00).toChar())
    }
}

/** `strconv.QuoteRune` for a character of a message; an invalid byte is shown as `'\xff'`. */
internal fun quoteRune(bytes: ByteArray, at: Int): String {
    val rune = runeAt(bytes, at)
    if (rune.code == REPLACEMENT && rune.size == 1) return "'\\x${(bytes[at].toInt() and 0xFF).toString(16)}'"
    return buildString { append('\''); appendQuoted(rune.code, '\''); append('\'') }
}

/** `strconv.Quote`: the text in double quotes with Go escapes. */
internal fun quote(text: String): String = buildString {
    append('"')
    var i = 0
    while (i < text.length) {
        val c = text[i++]
        val pair = c.isHighSurrogate() && i < text.length && text[i].isLowSurrogate()
        appendQuoted(if (pair) 0x10000 + ((c.code - 0xD800) shl 10) + (text[i++].code - 0xDC00) else c.code, '"')
    }
    append('"')
}

private fun StringBuilder.appendQuoted(code: Int, quote: Char) {
    when {
        code == quote.code || code == '\\'.code -> append('\\').append(code.toChar())
        isPrintable(code) -> appendRune(code)
        code == 7 -> append("\\a")
        code == 8 -> append("\\b")
        code == 12 -> append("\\f")
        code == 10 -> append("\\n")
        code == 13 -> append("\\r")
        code == 9 -> append("\\t")
        code == 11 -> append("\\v")
        code < 0x20 || code == 0x7F -> append("\\x").append(code.toString(16).padStart(2, '0'))
        code < 0x10000 -> append("\\u").append(code.toString(16).padStart(4, '0'))
        else -> append("\\U").append(code.toString(16).padStart(8, '0'))
    }
}

/** `unicode.IsPrint`. Characters above U+FFFF have no category in common Kotlin and count as printable. */
internal fun isPrintable(code: Int): Boolean {
    if (code == 0x20 || code >= 0x10000) return true
    return when (code.toChar().category) {
        CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.SURROGATE, CharCategory.PRIVATE_USE, CharCategory.UNASSIGNED,
        CharCategory.SPACE_SEPARATOR, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR -> false
        else -> true
    }
}

/** The spaces that `fmt.Sscanf` skips. */
internal fun isSpace(c: Char): Boolean = when (c) {
    in '\t'..'\r', ' ', '\u0085', '\u00A0', '\u1680', in '\u2000'..'\u200A', '\u2028', '\u2029', '\u202F', '\u205F', '\u3000' -> true
    else -> false
}
