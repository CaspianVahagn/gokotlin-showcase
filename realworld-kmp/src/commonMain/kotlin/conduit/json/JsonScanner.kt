package conduit.json

import conduit.golang.appendRune
import conduit.golang.decodeGo
import conduit.golang.isCutOff
import conduit.golang.isPrintable
import conduit.golang.quoteRune
import conduit.golang.quoted
import conduit.golang.runeAt

/** Input that is not JSON, with the text of Go's `encoding/json`. */
class JsonException(message: String) : IllegalArgumentException(message)

/**
 * Reads JSON from [bytes]. kotlinx.serialization reports errors in its own words and rejects or merges other things than Go does,
 * so request bodies are read with this one. [endError] says why the input ends too early, when it does not simply end.
 */
class JsonScanner(private val bytes: ByteArray, private val endError: String? = null) {
    private var pos = 0

    /**
     * Checks the first value and goes back to its start. What follows it is an error only with [alone]: Go's `Decoder` ignores it,
     * `Unmarshal` does not. Iterative: a body may nest 10,000 levels.
     */
    fun check(alone: Boolean = false) {
        skipSpace()
        val start = pos
        if (pos == bytes.size) throw JsonException(endError ?: "EOF")
        checkValue()
        skipSpace()
        if (alone && pos < bytes.size) invalidCharacter("after top-level value")
        pos = start
    }

    private fun checkValue() {
        val open = ArrayList<Boolean>() // true for an object, false for an array
        while (true) {
            when (bytes[pos].toInt().toChar()) {
                '{', '[' -> {
                    val isObject = bytes[pos].toInt().toChar() == '{'
                    if (open.size == MAX_DEPTH) throw JsonException("exceeded max depth")
                    pos++
                    if (nextIs(if (isObject) '}' else ']')) {
                        pos++
                    } else {
                        open += isObject
                        if (isObject) checkKey()
                        continue
                    }
                }
                '"' -> checkString()
                'n' -> checkLiteral("null")
                't' -> checkLiteral("true")
                'f' -> checkLiteral("false")
                '-', in '0'..'9' -> checkNumber()
                else -> invalidCharacter("looking for beginning of value")
            }
            // behind a value: close what ends here, or go on to the next member or element
            while (true) {
                val isObject = open.lastOrNull() ?: return
                if (nextIs(',')) {
                    pos++
                    requireMore()
                    if (isObject) checkKey()
                    break
                }
                if (!nextIs(if (isObject) '}' else ']')) invalidCharacter(if (isObject) "after object key:value pair" else "after array element")
                pos++
                open.removeAt(open.lastIndex)
            }
        }
    }

    private fun checkKey() {
        if (!nextIs('"')) invalidCharacter("looking for beginning of object key string")
        checkString()
        if (!nextIs(':')) invalidCharacter("after object key")
        pos++
        requireMore()
    }

    private fun checkLiteral(literal: String) {
        for (c in literal) {
            if (pos == bytes.size) unexpectedEnd()
            if (bytes[pos] != c.code.toByte()) invalidCharacter("in literal $literal (expecting '$c')")
            pos++
        }
    }

    private fun checkNumber() {
        if (bytes[pos] == '-'.code.toByte()) pos++
        if (pos < bytes.size && bytes[pos] == '0'.code.toByte()) pos++ else checkDigits()
        if (pos < bytes.size && bytes[pos] == '.'.code.toByte()) {
            pos++
            checkDigits()
        }
        if (pos < bytes.size && bytes[pos].toInt().toChar() in "eE") {
            pos++
            if (pos < bytes.size && bytes[pos].toInt().toChar() in "+-") pos++
            checkDigits()
        }
        // only the end of the input tells that a number is complete
        if (pos == bytes.size && endError != null) unexpectedEnd()
    }

    private fun checkDigits() {
        if (pos == bytes.size) unexpectedEnd()
        if (!isDigit(pos)) invalidCharacter("in numeric literal")
        while (pos < bytes.size && isDigit(pos)) pos++
    }

    private fun isDigit(at: Int) = bytes[at].toInt().toChar() in '0'..'9'

    private fun checkString() {
        pos++
        while (true) {
            if (pos == bytes.size) unexpectedEnd()
            val b = bytes[pos].toInt()
            when {
                b == '"'.code -> { pos++; return }
                b == '\\'.code -> checkEscape()
                b in 0 until 0x20 -> invalidCharacter("in string")
                b >= 0 -> pos++
                isCutOff(bytes, pos) -> unexpectedEnd()
                else -> pos += runeAt(bytes, pos).size // an invalid byte is accepted and read as U+FFFD
            }
        }
    }

    private fun checkEscape() {
        if (pos + 1 == bytes.size) unexpectedEnd()
        when (bytes[pos + 1].toInt().toChar()) {
            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> pos += 2
            'u' -> {
                val end = minOf(pos + 6, bytes.size)
                val valid = (pos + 2 until end).all { hexDigit(it) >= 0 }
                if (!valid) invalidEscape(end)
                if (end < pos + 6) unexpectedEnd()
                pos = end
            }
            else -> invalidEscape(pos + 2)
        }
    }

    private fun invalidEscape(end: Int): Nothing {
        val what = bytes.decodeGo(pos, end)
        val plain = what.none { it == '`' || it == '\uFFFD' || it == ' ' || !isPrintable(it.code) }
        throw JsonException("invalid escape sequence ${if (plain) "`$what`" else quoted(bytes, pos, end, '"')} in string")
    }

    private fun invalidCharacter(where: String): Nothing {
        if (pos == bytes.size) unexpectedEnd()
        throw JsonException("invalid character ${quoteRune(bytes, pos)} $where")
    }

    private fun unexpectedEnd(): Nothing = throw JsonException(endError ?: "unexpected EOF")

    private fun hexDigit(at: Int): Int = when (val c = bytes[at].toInt().toChar()) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun skipSpace() {
        while (pos < bytes.size && bytes[pos].toInt().toChar() in " \t\r\n") pos++
    }

    private fun requireMore() {
        skipSpace()
        if (pos == bytes.size) unexpectedEnd()
    }

    private fun nextIs(c: Char): Boolean {
        requireMore()
        return bytes[pos] == c.code.toByte()
    }

    // ---- reading of input that check() has accepted

    /** `null`, `string`, `number`, `bool`, `object` or `array`: how Go names what comes next. */
    fun kind(): String {
        skipSpace()
        return when (bytes[pos].toInt().toChar()) {
            'n' -> "null"
            '"' -> "string"
            't', 'f' -> "bool"
            '{' -> "object"
            '[' -> "array"
            else -> "number"
        }
    }

    fun skip() {
        skipSpace()
        checkValue()
    }

    /** Calls [member] with every key; it has to read or skip the value. */
    fun members(member: (String) -> Unit) = entries('}') {
        val key = string()
        nextIs(':')
        pos++
        member(key)
    }

    /** Calls [element] before every element with its index; it has to read or skip it. */
    fun elements(element: (Int) -> Unit) = entries(']', element)

    private inline fun entries(end: Char, entry: (Int) -> Unit) {
        skipSpace()
        pos++
        var index = 0
        while (!nextIs(end)) {
            if (nextIs(',')) pos++
            skipSpace()
            entry(index++)
        }
        pos++
    }

    fun string(): String {
        skipSpace()
        val start = pos
        checkString()
        val end = pos - 1
        if ((start + 1 until end).none { bytes[it] == '\\'.code.toByte() }) return bytes.decodeGo(start + 1, end)
        return unquote(start + 1, end)
    }

    fun double(): Double {
        skipSpace()
        val start = pos
        checkNumber()
        val value = bytes.decodeToString(start, pos).toDouble()
        if (value.isInfinite()) throw JsonException("number out of range")
        return value
    }

    private fun unquote(start: Int, end: Int): String = buildString(end - start) {
        var i = start
        while (i < end) {
            if (bytes[i] != '\\'.code.toByte()) {
                val rune = runeAt(bytes, i, end)
                appendRune(rune.code)
                i += rune.size
                continue
            }
            when (val c = bytes[i + 1].toInt().toChar()) {
                'b' -> append('\b')
                'f' -> append('\u000C')
                'n' -> append('\n')
                'r' -> append('\r')
                't' -> append('\t')
                'u' -> {
                    val unit = unit(i)
                    val next = if (unit.isHighSurrogate() && i + 11 < end && bytes[i + 6] == '\\'.code.toByte() && bytes[i + 7] == 'u'.code.toByte()) unit(i + 6) else null
                    when {
                        next != null && next.isLowSurrogate() -> { append(unit).append(next); i += 6 }
                        unit.isSurrogate() -> append('\uFFFD') // half a pair
                        else -> append(unit)
                    }
                    i += 4
                }
                else -> append(c)
            }
            i += 2
        }
    }

    /** The UTF-16 unit of the `\uXXXX` at [at]. */
    private fun unit(at: Int): Char = (2..5).fold(0) { code, i -> code * 16 + hexDigit(at + i) }.toChar()

    private companion object {
        const val MAX_DEPTH = 10_000
    }
}
