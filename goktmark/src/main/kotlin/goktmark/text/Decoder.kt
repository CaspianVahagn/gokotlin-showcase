package goktmark.text

import go.io.Writer
import go.unicode.utf8.encodeRune
import goktmark.util.CopyOnWriteBuffer
import goktmark.util.b
import goktmark.util.indexByte
import goktmark.util.isAlphaNumeric
import goktmark.util.isHexDecimal
import goktmark.util.isNumeric
import goktmark.util.isPunct
import goktmark.util.lookUpHTML5EntityByName
import goktmark.util.readWhile
import goktmark.util.toValidRune

/**
 * A Decoder decodes a byte slice, e.g. resolving backslash escapes and character references, and returns or writes out the decoded bytes.
 *
 * Note that this interface is not intended to 'normalize' a byte slice, but to decode it.
 * For example, CommonMark requires that code spans normalize leading spaces, trailing spaces and newlines, but this interface does not do that.
 */
interface Decoder {
    /** Decode decodes the given byte slice and returns the decoded bytes. */
    fun decode(b: ByteArray): ByteArray

    /** DecodeTo decodes the given byte slice and writes the decoded bytes to w; it returns the number of bytes written. */
    fun decodeTo(w: Writer, b: ByteArray): Int
}

class DecoderConfig {
    var escapedSpace = false
}

/** DecoderOption is a function that configures a decoder. */
typealias DecoderOption = (DecoderConfig) -> Unit

/** WithEscapedSpace configures the decoder to treat escaped spaces as an empty character. */
fun withEscapedSpace(): DecoderOption = { cfg -> cfg.escapedSpace = true }

/**
 * DefaultDecoder is the default implementation of the Decoder interface.
 *
 * CommonMark defines texts except some inline elements (e.g., code span, auto link, etc)
 * can contain character references and backslash escapes. This decoder decodes them.
 *
 * - decodes entity references (e.g., `&amp; -> &`)
 * - decodes numeric character references (e.g., `&#x26; -> &`)
 * - decodes `\` escaped punctuations (e.g., `\* -> *`)
 *   - If WithEscapedSpace is set, it will also decode `\ ` to an empty character.
 */
class DefaultDecoder internal constructor(private val cfg: DecoderConfig) : Decoder {
    /**
     * The scan that Decode and DecodeTo share (upstream spells it out twice): it calls [emitSource] with a range of [b] and
     * [emitBytes] with decoded bytes, in order, and returns the start of the rest of [b] that nobody has emitted yet.
     *
     * Instead of scanning every byte, it jumps directly between the cached positions of the next '&' and '\\', re-deriving via
     * indexByte only the cursor that was actually consumed (or overrun) by the last match.
     */
    private inline fun scan(
        b: ByteArray,
        emitSource: (Int, Int) -> Unit,
        emitBytes: (ByteArray, Int, Int) -> Unit,
    ): Int {
        val limit = b.size
        var ampPos = indexByte(b, 0, '&'.b)
        var bsPos = indexByte(b, 0, '\\'.b)
        var n = 0
        while (ampPos != -1 || bsPos != -1) {
            val i = if (bsPos != -1 && (ampPos == -1 || bsPos < ampPos)) bsPos else ampPos
            var next = i + 1
            if (b[i] == '\\'.b) {
                if (i < limit - 1 && (isPunct(b[next]) || cfg.escapedSpace && b[next] == ' '.b)) {
                    emitSource(n, i)
                    if (b[next] != ' '.b) {
                        emitSource(next, next + 1)
                    }
                    n = next + 1
                    next = n
                }
            } else { // b[i] == '&'
                val pos = i
                var handled = false
                if (next < limit) {
                    if (b[next] == '#'.b) {
                        val nnext = next + 1
                        if (nnext < limit) {
                            val nc = b[nnext]
                            if (nc == 'x'.b || nc == 'X'.b) { // code point like #x22;
                                val start = nnext + 1
                                val j = readWhile(b, start, limit) { isHexDecimal(it) }
                                if (j > start && j < limit && b[j] == ';'.b && j - start < 7) {
                                    var v = 0
                                    for (k in start until j) v = v * 16 + hexValue(b[k])
                                    emitSource(n, pos)
                                    n = j + 1
                                    val buf = ByteArray(6)
                                    val runeSize = encodeRune(buf, toValidRune(v.toChar()))
                                    emitBytes(buf, 0, runeSize)
                                    next = n
                                    handled = true
                                }
                            } else if (nc >= '0'.b && nc <= '9'.b) { // code point like #1234;
                                val start = nnext
                                val j = readWhile(b, start, limit) { isNumeric(it) }
                                if (j > start && j < limit && j - start < 8 && b[j] == ';'.b) {
                                    var v = 0
                                    for (k in start until j) v = v * 10 + (b[k] - '0'.b)
                                    emitSource(n, pos)
                                    n = j + 1
                                    val buf = ByteArray(6)
                                    val runeSize = encodeRune(buf, toValidRune(v.toChar()))
                                    emitBytes(buf, 0, runeSize)
                                    next = n
                                    handled = true
                                }
                            }
                        }
                    } else {
                        val start = next
                        val j = readWhile(b, start, limit) { isAlphaNumeric(it) }
                        if (j > start && j < limit && b[j] == ';'.b) {
                            val entity = lookUpHTML5EntityByName(b.unsafeString(start, j))
                            if (entity != null) {
                                emitSource(n, pos)
                                n = j + 1
                                emitBytes(entity.characters, 0, entity.characters.size)
                                next = n
                                handled = true
                            }
                        }
                    }
                }
                if (!handled) {
                    next = pos + 1
                }
            }
            if (ampPos != -1 && ampPos < next) {
                ampPos = indexByte(b, next, '&'.b)
            }
            if (bsPos != -1 && bsPos < next) {
                bsPos = indexByte(b, next, '\\'.b)
            }
        }
        return n
    }

    private fun hexValue(c: Byte): Int = when {
        c <= '9'.b -> c - '0'.b
        c <= 'F'.b -> c - 'A'.b + 10
        else -> c - 'a'.b + 10
    }

    /** Decode implements the [Decoder] interface. */
    override fun decode(b: ByteArray): ByteArray {
        if (indexByte(b, 0, '&'.b) == -1 && indexByte(b, 0, '\\'.b) == -1) return b
        val cob = CopyOnWriteBuffer(b)
        val n = scan(b, { from, to -> cob.writeRange(b, from, to) }, { bytes, from, to -> cob.writeRange(bytes, from, to) })
        if (cob.isCopied()) {
            cob.writeRange(b, n, b.size)
        }
        return cob.bytes()
    }

    /** DecodeTo implements the [Decoder] interface. */
    override fun decodeTo(w: Writer, b: ByteArray): Int {
        var written = 0
        val n = scan(
            b,
            { from, to -> written += w.write(b.view(from, to)) },
            { bytes, from, to -> written += w.write(bytes.view(from, to)) },
        )
        written += w.write(b.view(n))
        return written
    }
}

/** NewDecoder creates a new Decoder with the given options. */
fun newDecoder(vararg opts: DecoderOption): DefaultDecoder =
    DefaultDecoder(DecoderConfig().apply { opts.forEach { it(this) } })

private class IdentityDecoderImpl : Decoder {
    override fun decode(b: ByteArray): ByteArray = b

    override fun decodeTo(w: Writer, b: ByteArray): Int = w.write(b)
}

/** IdentityDecoder is a decoder that does not perform any decoding and returns the bytes as is. */
val IdentityDecoder: Decoder = IdentityDecoderImpl()
