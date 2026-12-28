package mqqt.codec

import go.unicode.utf8.valid

/** The largest remaining length that four varint bytes hold (268,435,455, 3.1.1 section 2.2.3). */
const val MAX_VARINT = 268_435_455

/** The number of bytes the variable byte integer [value] takes. */
fun varintSize(value: Int): Int = when {
    value < 128 -> 1
    value < 16_384 -> 2
    value < 2_097_152 -> 3
    else -> 4
}

/**
 * A read position over the body of one packet. The strings it returns share the body's memory ([unsafeString]): a body is
 * a fresh array per packet that nobody writes again, so the topic of a PUBLISH costs no copy on the hot path.
 */
class ByteCursor {
    var bytes: ByteArray = ByteArray(0)
        private set
    var pos: Int = 0
    private var end: Int = 0

    val remaining: Int get() = end - pos

    fun reset(body: ByteArray) {
        bytes = body
        pos = 0
        end = body.size
    }

    private fun need(n: Int) {
        if (end - pos < n) malformed("packet ends early: $n more bytes needed at $pos of $end")
    }

    fun u8(): Int {
        need(1)
        return bytes[pos++].toInt() and 0xff
    }

    fun u16(): Int {
        need(2)
        val v = ((bytes[pos].toInt() and 0xff) shl 8) or (bytes[pos + 1].toInt() and 0xff)
        pos += 2
        return v
    }

    fun u32(): Long {
        need(4)
        var v = 0L
        repeat(4) { v = (v shl 8) or (bytes[pos++].toLong() and 0xff) }
        return v
    }

    /** A variable byte integer, at most four bytes ([MQTT-1.5.5-1]). */
    fun varint(): Int {
        var value = 0
        var shift = 0
        repeat(4) {
            val b = u8()
            value = value or ((b and 0x7f) shl shift)
            if (b and 0x80 == 0) return value
            shift += 7
        }
        malformed("variable byte integer longer than 4 bytes")
    }

    /** Binary data: a two-byte length and the bytes, a view of the body (no copy). */
    fun binary(): ByteArray {
        val n = u16()
        need(n)
        val b = bytes.view(pos, pos + n)
        pos += n
        return b
    }

    /** A UTF-8 encoded string ([MQTT-1.5.3-1]: well-formed UTF-8, [MQTT-1.5.3-2]: no U+0000), without a copy. */
    fun utf8(): String {
        val n = u16()
        need(n)
        val from = pos
        pos += n
        val view = bytes.view(from, pos)
        if (!valid(view)) malformed("string is not valid UTF-8")
        if (view.indexOf(0) >= 0) malformed("string contains U+0000")
        return bytes.unsafeString(from, pos)
    }

    /** The rest of the body (a PUBLISH payload), a view. */
    fun rest(): ByteArray {
        val b = bytes.view(pos, end)
        pos = end
        return b
    }
}

fun ByteBuilder.u8(v: Int) = append(v.toByte())

fun ByteBuilder.u16(v: Int) {
    append((v shr 8).toByte())
    append(v.toByte())
}

fun ByteBuilder.u32(v: Long) {
    append((v shr 24).toByte())
    append((v shr 16).toByte())
    append((v shr 8).toByte())
    append(v.toByte())
}

fun ByteBuilder.varint(value: Int) {
    var v = value
    do {
        var b = v and 0x7f
        v = v ushr 7
        if (v > 0) b = b or 0x80
        append(b.toByte())
    } while (v > 0)
}

fun ByteBuilder.utf8(s: String) {
    u16(s.length)
    append(s)
}

fun ByteBuilder.binary(b: ByteArray) {
    u16(b.size)
    append(b)
}
