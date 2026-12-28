// Small helpers for byte-oriented code. Kotlin's Byte is signed (Go's int8); the Markdown sources are bytes 0..255.
package goktmark.util

/** The byte of an ASCII character: `c == 'a'.b`. */
inline val Char.b: Byte get() = code.toByte()

/** The unsigned value of a byte, 0..255, e.g. for a table index. */
inline val Byte.u: Int get() = toInt() and 0xff

/** `bytes.IndexByte(b[from:], c)` as an index into [b], or -1. */
fun indexByte(b: ByteArray, from: Int, c: Byte): Int {
    if (from >= b.size) return -1
    val i = go.bytes.indexByte(b.view(from), c.toUByte())
    return if (i == -1) -1 else from + i
}
