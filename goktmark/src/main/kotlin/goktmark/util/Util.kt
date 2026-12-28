// Package util provides utility functions for the goldmark.
package goktmark.util

import go.bufio.newWriter
import go.bufio.newWriterSize
import go.bytes.Buffer
import go.io.Writer
import go.net.url.queryEscape
import go.slices.sortFunc
import go.strings.Builder
import go.unicode.isPunct as unicodeIsPunct
import go.unicode.isSpace as unicodeIsSpace
import go.unicode.isSymbol
import go.unicode.utf8.decodeRune
import go.unicode.utf8.runeStart
import go.unicode.utf8.validRune

/** A CopyOnWriteBuffer is a byte buffer that copies buffer when it need to be changed. */
class CopyOnWriteBuffer(private val original: ByteArray) {
    private var buf: ByteBuilder? = null

    /** Write writes given bytes to the buffer. Write allocate new buffer and clears it at the first time. */
    fun write(value: ByteArray) {
        copyOnWrite(false).append(value)
    }

    /** Writes `value[from until to]`. */
    fun writeRange(value: ByteArray, from: Int, to: Int) {
        copyOnWrite(false).append(value, from, to)
    }

    /** WriteString writes given string to the buffer. WriteString allocate new buffer and clears it at the first time. */
    fun writeString(value: String) {
        copyOnWrite(false).append(value)
    }

    /** Append appends given bytes to the buffer. Append copy buffer at the first time. */
    fun append(value: ByteArray) {
        copyOnWrite(true).append(value)
    }

    /** AppendString appends given string to the buffer. AppendString copy buffer at the first time. */
    fun appendString(value: String) {
        copyOnWrite(true).append(value)
    }

    /** WriteByte writes the given byte to the buffer. It allocate new buffer and clears it at the first time. */
    fun writeByte(c: Byte) {
        copyOnWrite(false).append(c)
    }

    /** AppendByte appends given bytes to the buffer. AppendByte copy buffer at the first time. */
    fun appendByte(c: Byte) {
        copyOnWrite(true).append(c)
    }

    private fun copyOnWrite(keepContent: Boolean): ByteBuilder {
        var b = buf
        if (b == null) {
            b = ByteBuilder(original.size + 20)
            if (keepContent) b.append(original)
            buf = b
        }
        return b
    }

    /** Bytes returns bytes of this buffer. */
    fun bytes(): ByteArray = buf?.bytes() ?: original

    /** IsCopied returns true if buffer has been copied, otherwise false. */
    fun isCopied(): Boolean = buf != null
}

/**
 * ReadWhile read the given bytes while pred is true: it returns the index of the first byte of `bs[start until stop]`
 * that does not satisfy pred. Go's second result (some byte matched) is `result > start`.
 */
inline fun readWhile(bs: ByteArray, start: Int, stop: Int, pred: (Byte) -> Boolean): Int {
    var j = start
    while (j < stop && pred(bs[j])) j++
    return j
}

/** IsBlank returns true if the given string is all space characters. */
fun isBlank(bs: ByteArray): Boolean {
    for (b in bs) {
        if (!isSpace(b)) return false
    }
    return true
}

/** VisualizeSpaces visualize invisible space characters. */
fun visualizeSpaces(bs: ByteArray): ByteArray {
    val out = ByteBuilder(bs.size * 2)
    for (b in bs) {
        when (b) {
            ' '.b -> out.append("[SPACE]")
            '\t'.b -> out.append("[TAB]")
            '\n'.b -> out.append("[NEWLINE]\n")
            '\r'.b -> out.append("[CR]")
            0x0b.toByte() -> out.append("[VTAB]")
            0.toByte() -> out.append("[NUL]")
            else -> out.append(b)
        }
    }
    // U+FFFD is the three bytes EF BF BD
    val bytes = out.bytes()
    val result = ByteBuilder(bytes.size)
    var i = 0
    while (i < bytes.size) {
        if (i + 2 < bytes.size && bytes[i].u == 0xef && bytes[i + 1].u == 0xbf && bytes[i + 2].u == 0xbd) {
            result.append("[U+FFFD]")
            i += 3
        } else {
            result.append(bytes[i])
            i++
        }
    }
    return result.bytes()
}

/** TabWidth calculates actual width of a tab at the given position. */
fun tabWidth(currentPos: Int): Int = 4 - currentPos % 4

/**
 * IndentPosition searches an indent position with the given width for the given line.
 * If the line contains tab characters, paddings may be not zero.
 * currentPos==0 and width==2:
 *
 *     position: 0    1
 *               [TAB]aaaa
 *     width:    1234 5678
 *
 * width=2 is in the tab character. In this case, IndentPosition returns (pos=1, padding=2).
 * The result is (-1, -1) if the line is indented less than width.
 */
fun indentPosition(bs: ByteArray, currentPos: Int, width: Int): Pair<Int, Int> = indentPositionPadding(bs, currentPos, 0, width)

/**
 * IndentPositionPadding searches an indent position with the given width for the given line.
 * This function is mostly same as IndentPosition except this function takes account into additional paddings.
 */
fun indentPositionPadding(bs: ByteArray, currentPos: Int, paddingv: Int, width: Int): Pair<Int, Int> {
    if (width == 0) return 0 to paddingv
    var w = 0
    var i = 0
    val l = bs.size
    var p = paddingv
    while (i < l) {
        if (p > 0) {
            p--
            w++
            i++
            continue
        }
        if (bs[i] == '\t'.b && w < width) {
            w += tabWidth(currentPos + w)
        } else if (bs[i] == ' '.b && w < width) {
            w++
        } else {
            break
        }
        i++
    }
    if (w >= width) return i - paddingv to w - width
    return -1 to -1
}

/** IndentWidth calculate an indent width for the given line: (width, pos). */
fun indentWidth(bs: ByteArray, currentPos: Int): Pair<Int, Int> {
    var width = 0
    var pos = 0
    for (i in 0 until bs.size) {
        when (bs[i]) {
            ' '.b -> {
                width++
                pos++
            }
            '\t'.b -> {
                width += tabWidth(currentPos + width)
                pos++
            }
            else -> return width to pos
        }
    }
    return width to pos
}

/** IndentWidthN is like [indentWidth] but stops scanning once the width reaches limit, so that the cost does not depend on the length of the indent. */
fun indentWidthN(bs: ByteArray, currentPos: Int, limit: Int): Pair<Int, Int> {
    var width = 0
    var pos = 0
    while (pos < bs.size && width < limit) {
        when (bs[pos]) {
            ' '.b -> width++
            '\t'.b -> width += tabWidth(currentPos + width)
            else -> return width to pos
        }
        pos++
    }
    return width to pos
}

/** FirstNonSpacePosition returns a position line that is a first nonspace character. */
fun firstNonSpacePosition(bs: ByteArray): Int {
    var i = 0
    while (i < bs.size) {
        val c = bs[i]
        if (c == ' '.b || c == '\t'.b) {
            i++
            continue
        }
        if (c == '\n'.b) return -1
        return i
    }
    return -1
}

/** TrimLeft trims characters in the given b from head of the bs. bytes.TrimLeft offers same functionalities, but bytes.TrimLeft allocates new buffer for the result. */
fun trimLeft(bs: ByteArray, b: ByteArray): ByteArray = bs.view(trimLeftLength(bs, b))

/** TrimRight trims characters in the given b from tail of the bs. */
fun trimRight(bs: ByteArray, b: ByteArray): ByteArray = bs.view(0, bs.size - trimRightLength(bs, b))

/** TrimLeftLength returns a length of leading specified characters. */
fun trimLeftLength(bs: ByteArray, b: ByteArray): Int {
    var i = 0
    while (i < bs.size) {
        val c = bs[i]
        var found = false
        for (j in 0 until b.size) {
            if (c == b[j]) {
                found = true
                break
            }
        }
        if (!found) break
        i++
    }
    return i
}

/** TrimRightLength returns a length of trailing specified characters. */
fun trimRightLength(bs: ByteArray, b: ByteArray): Int {
    var i = bs.size - 1
    while (i >= 0) {
        val c = bs[i]
        var found = false
        for (j in 0 until b.size) {
            if (c == b[j]) {
                found = true
                break
            }
        }
        if (!found) break
        i--
    }
    return bs.size - (i + 1)
}

/** TrimLeftSpaceLength returns a length of leading space characters. */
fun trimLeftSpaceLength(bs: ByteArray): Int {
    var i = 0
    while (i < bs.size) {
        if (!isSpace(bs[i])) break
        i++
    }
    return i
}

/** TrimRightSpaceLength returns a length of trailing space characters. */
fun trimRightSpaceLength(bs: ByteArray): Int {
    val l = bs.size
    var i = l - 1
    while (i >= 0) {
        if (!isSpace(bs[i])) break
        i--
    }
    if (i < 0) return l
    return l - 1 - i
}

/** TrimLeftSpace returns a subslice of the given bytes by slicing off all leading space characters. */
fun trimLeftSpace(bs: ByteArray): ByteArray = trimLeft(bs, spaces)

/** TrimRightSpace returns a subslice of the given bytes by slicing off all trailing space characters. */
fun trimRightSpace(bs: ByteArray): ByteArray = trimRight(bs, spaces)

/** DoFullUnicodeCaseFolding performs full unicode case folding to given bytes. */
fun doFullUnicodeCaseFolding(v: ByteArray): ByteArray {
    val cob = CopyOnWriteBuffer(v)
    var n = 0
    var i = 0
    while (i < v.size) {
        val c = v[i].u
        if (c < 0xb5) {
            if (c >= 0x41 && c <= 0x5a) {
                // A-Z to a-z
                cob.writeRange(v, n, i)
                cob.writeByte((c + 32).toByte())
                n = i + 1
            }
            i++
            continue
        }

        if (!runeStart(v[i].toUByte())) {
            i++
            continue
        }
        val (r, length) = decodeRune(v.view(i))
        if (r == RUNE_ERROR) {
            i++
            continue
        }
        val folded = unicodeCaseFoldings[r.code]
        if (folded == null) {
            i++
            continue
        }

        cob.writeRange(v, n, i)
        cob.writeString(folded)
        i += length
        n = i
    }
    if (cob.isCopied()) {
        cob.writeRange(v, n, v.size)
    }
    return cob.bytes()
}

/** ReplaceSpaces replaces sequence of spaces with the given repl. */
fun replaceSpaces(bs: ByteArray, repl: Byte): ByteArray {
    val cob = CopyOnWriteBuffer(bs)
    var start = -1
    var n = 0
    for (i in 0 until bs.size) {
        val iss = isSpace(bs[i])
        if (start < 0) {
            if (iss) {
                start = i
            }
            continue
        }
        if (iss) continue
        cob.writeRange(bs, n, start)
        cob.writeByte(repl)
        n = i
        start = -1
    }
    if (start >= 0) {
        if (cob.isCopied()) {
            cob.writeRange(bs, n, start)
            cob.writeByte(repl)
        }
    } else if (cob.isCopied()) {
        cob.writeRange(bs, n, bs.size)
    }
    return cob.bytes()
}

/** ToRune decode given bytes start at pos and returns a rune. */
fun toRune(bs: ByteArray, pos: Int): Char {
    var i = pos
    while (i >= 0) {
        if (runeStart(bs[i].toUByte())) break
        i--
    }
    val (r, _) = decodeRune(bs.view(i))
    return r
}

/** ToValidRune returns 0xFFFD if the given rune is invalid, otherwise v. */
fun toValidRune(v: Char): Char = if (v.code == 0 || !validRune(v)) RUNE_ERROR else v

/**
 * ToLinkReference converts given bytes into a valid link reference string.
 * ToLinkReference trims leading and trailing spaces, performs unicode case folding, and replaces sequences of spaces with a single space character.
 */
fun toLinkReference(v: ByteArray): String {
    val b = trimRightSpace(trimLeftSpace(v))
    // Upstream: DoFullUnicodeCaseFolding, then ReplaceSpaces(' '), two copies. Here one pass and one buffer, made at the first
    // byte that changes (a label without capitals, tabs or double spaces is the string of the trimmed bytes). The folding
    // touches no space byte, so the space runs are the same in both orders; a single ' ' run is replaced by itself.
    var out: ByteBuilder? = null
    var n = 0 // b[n until i] is not in out yet
    var i = 0
    while (i < b.size) {
        val c = b[i].u
        if (isSpace(b[i])) {
            var j = i + 1
            while (j < b.size && isSpace(b[j])) {
                j++
            }
            if (j - i > 1 || c != ' '.code) {
                val o = out ?: ByteBuilder(b.size).also { out = it }
                o.append(b, n, i)
                o.append(' '.b)
                n = j
            }
            i = j
            continue
        }
        if (c < 0xb5) {
            if (c >= 0x41 && c <= 0x5a) {
                // A-Z to a-z
                val o = out ?: ByteBuilder(b.size).also { out = it }
                o.append(b, n, i)
                o.append((c + 32).toByte())
                n = i + 1
            }
            i++
            continue
        }
        if (!runeStart(b[i].toUByte())) {
            i++
            continue
        }
        val (r, length) = decodeRune(b.view(i))
        val folded = if (r == RUNE_ERROR) null else unicodeCaseFoldings[r.code]
        if (folded == null) {
            i++
            continue
        }
        val o = out ?: ByteBuilder(b.size + 8).also { out = it }
        o.append(b, n, i)
        o.append(folded)
        i += length
        n = i
    }
    val o = out ?: return bytesToReadOnlyString(b)
    o.append(b, n, b.size)
    return bytesToReadOnlyString(o.bytes())
}

/** U+FFFD, utf8.RuneError. */
const val RUNE_ERROR: Char = '�'

private val htmlQuote = "&quot;".toByteArray()
private val htmlAmp = "&amp;".toByteArray()
private val htmlLess = "&lt;".toByteArray()
private val htmlGreater = "&gt;".toByteArray()
private val htmlNull = "�".toByteArray()
private val htmlSpace = "%20".toByteArray()

private val htmlEscapeTable: Array<ByteArray?> = arrayOfNulls<ByteArray>(256).also {
    it[0] = htmlNull
    it['"'.code] = htmlQuote
    it['&'.code] = htmlAmp
    it['<'.code] = htmlLess
    it['>'.code] = htmlGreater
}

/** EscapeHTMLByte returns HTML escaped bytes if the given byte should be escaped, otherwise nil. */
fun escapeHTMLByte(b: Byte): ByteArray? = htmlEscapeTable[b.u]

/** EscapeHTML escapes characters that should be escaped in HTML text. */
fun escapeHTML(v: ByteArray): ByteArray {
    val cob = CopyOnWriteBuffer(v)
    var n = 0
    for (i in 0 until v.size) {
        val escaped = htmlEscapeTable[v[i].u]
        if (escaped != null) {
            cob.writeRange(v, n, i)
            cob.write(escaped)
            n = i + 1
        }
    }
    if (cob.isCopied()) {
        cob.writeRange(v, n, v.size)
    }
    return cob.bytes()
}

/**
 * URLEscape escape the given URL.
 *
 * URL encoded values (%xx) are kept as is.
 */
fun urlEscape(v: ByteArray): ByteArray {
    val cob = CopyOnWriteBuffer(v)
    val limit = v.size
    var n = 0
    var i = 0

    while (i < limit) {
        val c = v[i]
        if (urlEscapeTable[c.u]) {
            i++
            continue
        }
        if (c == '%'.b && i + 2 < limit && isHexDecimal(v[i + 1]) && isHexDecimal(v[i + 2])) {
            i += 3
            continue
        }
        var u8len = utf8LenTable[c.u]
        if (u8len == 99) { // invalid utf8 leading byte, skip it
            i++
            continue
        }
        if (c == ' '.b) {
            cob.writeRange(v, n, i)
            cob.write(htmlSpace)
            i++
            n = i
            continue
        }
        if (c == '&'.b) {
            cob.writeRange(v, n, i)
            cob.write(htmlAmp)
            i++
            n = i
            continue
        }
        if (c == '\''.b) {
            cob.writeRange(v, n, i)
            cob.writeByte('\''.b)
            i++
            n = i
            continue
        }

        if (u8len > v.size) {
            u8len = v.size - 1
        }
        if (u8len == 0) {
            i++
            n = i
            continue
        }
        cob.writeRange(v, n, i)
        val stop = i + u8len
        if (stop > v.size) {
            i++
            n = i
            continue
        }
        cob.writeString(queryEscape(v.toGoString(i, stop)))
        i += u8len
        n = i
    }
    if (cob.isCopied() && n < limit) {
        cob.writeRange(v, n, limit)
    }
    return cob.bytes()
}

private val spaces = " \t\n\u000b\u000c\r".toByteArray()

/** Upstream's table has no \v and \f although its `spaces` (the bytes that trimLeftSpace trims) has them. */
private val spaceTable: BooleanArray = BooleanArray(256).also {
    for (c in " \t\n\r") it[c.code] = true
}

private val punctTable: BooleanArray = BooleanArray(256).also {
    for (c in "!\"#\$%&'()*+,-./:;<=>?@[\\]^_`{|}~") it[c.code] = true
}

/** The ASCII characters that a URL keeps as they are (everything else goes through the cases of urlEscape). */
private val urlEscapeTable: BooleanArray = BooleanArray(256).also {
    for (c in "!#\$()*+,-./:;=?@_~") it[c.code] = true
    for (c in '0'..'9') it[c.code] = true
    for (c in 'a'..'z') it[c.code] = true
    for (c in 'A'..'Z') it[c.code] = true
}

/** The length of the UTF-8 sequence that a byte starts: 1 for ASCII, 2..4, and 99 for a byte that cannot start a sequence. */
private val utf8LenTable: IntArray = IntArray(256).also {
    for (c in 0..255) {
        it[c] = when {
            c < 0x80 -> 1
            c < 0xc2 -> 99
            c < 0xe0 -> 2
            c < 0xf0 -> 3
            c < 0xf8 -> 4
            else -> 99
        }
    }
}

/** UTF8Len returns a byte length of the utf-8 character. */
fun utf8Len(b: Byte): Int = utf8LenTable[b.u]

/** IsPunct returns true if the given character is a punctuation, otherwise false. */
fun isPunct(c: Byte): Boolean = punctTable[c.u]

/** IsPunctRune returns true if the given rune is a punctuation, otherwise false. */
fun isPunctRune(r: Char): Boolean = isSymbol(r) || unicodeIsPunct(r)

/** IsSpace returns true if the given character is a space, otherwise false. */
fun isSpace(c: Byte): Boolean = spaceTable[c.u]

/** IsSpaceRune returns true if the given rune is a space, otherwise false. */
fun isSpaceRune(r: Char): Boolean = unicodeIsSpace(r)

/** IsNumeric returns true if the given character is a numeric, otherwise false. */
fun isNumeric(c: Byte): Boolean = c >= '0'.b && c <= '9'.b

/** IsHexDecimal returns true if the given character is a hexdecimal, otherwise false. */
fun isHexDecimal(c: Byte): Boolean = c >= '0'.b && c <= '9'.b || c >= 'a'.b && c <= 'f'.b || c >= 'A'.b && c <= 'F'.b

/** IsAlphaNumeric returns true if the given character is a alphabet or a numeric, otherwise false. */
fun isAlphaNumeric(c: Byte): Boolean = c >= 'a'.b && c <= 'z'.b || c >= 'A'.b && c <= 'Z'.b || c >= '0'.b && c <= '9'.b

/** A BufWriter is a subset of the bufio.Writer. A write that fails throws a GoError. */
interface BufWriter : Writer {
    fun writeByte(c: Byte)
    fun writeRune(r: Char): Int
    fun writeString(s: String): Int
    fun flush()
}

private class BytesBufferWriter(private val b: Buffer) : BufWriter {
    override fun write(p: ByteArray): Int = b.write(p)
    override fun writeByte(c: Byte) = b.writeByte(c.toUByte())
    override fun writeRune(r: Char): Int = b.writeRune(r)
    override fun writeString(s: String): Int = b.writeString(s)
    override fun flush() {}
}

private class StringsBuilderWriter(private val b: Builder) : BufWriter {
    override fun write(p: ByteArray): Int = b.write(p)
    override fun writeByte(c: Byte) = b.writeByte(c.toUByte())
    override fun writeRune(r: Char): Int = b.writeRune(r)
    override fun writeString(s: String): Int = b.writeString(s)
    override fun flush() {}
}

private class BufioWriterAdapter(private val b: go.bufio.Writer) : BufWriter {
    override fun write(p: ByteArray): Int = b.write(p)
    override fun writeByte(c: Byte) = b.writeByte(c.toUByte())
    override fun writeRune(r: Char): Int = b.writeRune(r)
    override fun writeString(s: String): Int = b.writeString(s)
    override fun flush() = b.flush()
}

/**
 * NewBufWriter returns a BufWriter that writes to w. A *bytes.Buffer and a *strings.Builder are written to directly and
 * need no Flush; a BufWriter is returned as it is; any other writer gets a bufio.Writer.
 *
 * Upstream's NewErrorBufWriter remembers the first error and makes later writes no-ops. A Kotlin write throws, so
 * the first failure ends the render and there is nothing to remember.
 */
fun newBufWriter(w: Writer): BufWriter {
    if (w is BufWriter) return w
    if (w is Buffer) return BytesBufferWriter(w)
    if (w is Builder) return StringsBuilderWriter(w)
    return BufioWriterAdapter(newWriter(w))
}

/** NewBufWriterSize is [newBufWriter] with the given size for the buffer of a bufio.Writer. */
fun newBufWriterSize(w: Writer, size: Int): BufWriter {
    if (w is BufWriter) return w
    if (w is Buffer) return BytesBufferWriter(w)
    if (w is Builder) return StringsBuilderWriter(w)
    return BufioWriterAdapter(newWriterSize(w, size))
}

/** A PrioritizedValue struct holds pair of an arbitrary value and a priority. */
class PrioritizedValue<T>(
    /** Value is an arbitrary value that you want to prioritize. */
    val value: T,
    /** Priority is a priority of the value. */
    val priority: Int,
)

/** PrioritizedValues is a slice of PrioritizedValue. */
typealias PrioritizedValues<T> = MutableList<PrioritizedValue<T>>

/** Sort sorts the PrioritizedValues in ascending order (Go's pdqsort, as upstream's sort.Slice: not stable above 12 elements). */
fun <T> MutableList<PrioritizedValue<T>>.sortByPriority() {
    sortFunc(this) { a, b -> a.priority.compareTo(b.priority) }
}

/** Remove removes the given value from this slice. */
fun <T> MutableList<PrioritizedValue<T>>.removeValue(v: T) {
    for (i in 0 until size) {
        if (this[i].value == v) {
            removeAt(i)
            return
        }
    }
}

/** Prioritized returns a new PrioritizedValue. */
fun <T> prioritized(v: T, priority: Int): PrioritizedValue<T> = PrioritizedValue(v, priority)

private fun bytesHash(b: ByteArray): ULong {
    var hash = 5381uL
    for (c in b) {
        hash = ((hash shl 5) + hash) + c.u.toULong()
    }
    return hash
}

/**
 * BytesFilter is a efficient data structure for checking whether bytes exist or not.
 * BytesFilter is thread-safe.
 */
interface BytesFilter {
    /** Add adds given bytes to this set. */
    fun add(b: ByteArray)

    /** AddString adds given string to this set. */
    fun addString(s: String)

    /** Contains return true if this set contains given bytes, otherwise false. */
    fun contains(b: ByteArray): Boolean

    /** ContainsString return true if this set contains given string, otherwise false. */
    fun containsString(s: String): Boolean

    /** Extend copies this filter and adds given bytes to new filter. */
    fun extend(vararg bs: ByteArray): BytesFilter

    /** ExtendString copies this filter and adds given string to new filter. Given string must be separated by a comma. */
    fun extendString(s: String): BytesFilter
}

private const val FILTER_THRESHOLD = 3
private const val FILTER_SLOTS = 64

private class BytesFilterImpl : BytesFilter {
    val chars = IntArray(256)
    val slots = arrayOfNulls<ArrayList<ByteArray>>(FILTER_SLOTS)

    override fun add(b: ByteArray) {
        val m = minOf(b.size, FILTER_THRESHOLD)
        for (i in 0 until m) {
            chars[b[i].u] = chars[b[i].u] or (1 shl i)
        }
        val h = (bytesHash(b) % FILTER_SLOTS.toULong()).toInt()
        (slots[h] ?: ArrayList<ByteArray>().also { slots[h] = it }).add(b)
    }

    override fun addString(s: String) {
        add(s.toByteArray())
    }

    private fun copyOfThis(): BytesFilterImpl {
        val f = BytesFilterImpl()
        this.chars.copyInto(f.chars)
        for (k in 0 until slots.size) {
            val v = slots[k]
            if (v != null) f.slots[k] = ArrayList(v)
        }
        return f
    }

    override fun extend(vararg bs: ByteArray): BytesFilter {
        val f = copyOfThis()
        for (b in bs) f.add(b)
        return f
    }

    override fun extendString(s: String): BytesFilter {
        val f = copyOfThis()
        f.addCommaSeparated(s)
        return f
    }

    fun addCommaSeparated(elements: String) {
        var start = 0
        for (i in 0 until elements.length) {
            if (elements[i] == ',') {
                add(elements.substring(start, i).toByteArray())
                start = i + 1
            }
        }
        if (start < elements.length) {
            add(elements.substring(start).toByteArray())
        }
    }

    override fun contains(b: ByteArray): Boolean {
        val m = minOf(b.size, FILTER_THRESHOLD)
        for (i in 0 until m) {
            if ((chars[b[i].u] and (1 shl i)) == 0) return false
        }
        val h = (bytesHash(b) % FILTER_SLOTS.toULong()).toInt()
        val slot = slots[h]
        if (slot == null || slot.isEmpty()) return false
        for (element in slot) {
            if (element.contentEquals(b)) return true
        }
        return false
    }

    override fun containsString(s: String): Boolean = contains(s.toByteArray())
}

/** NewBytesFilter returns a new BytesFilter. */
fun newBytesFilter(vararg elements: ByteArray): BytesFilter {
    val s = BytesFilterImpl()
    for (element in elements) s.add(element)
    return s
}

/** NewBytesFilterString returns a new BytesFilter. Given string must be separated by a comma. */
fun newBytesFilterString(elements: String): BytesFilter {
    val s = BytesFilterImpl()
    s.addCommaSeparated(elements)
    return s
}

/** BytesToReadOnlyString returns a string converted from given bytes (no copy: the string shares the bytes, upstream's unsafe.String). */
fun bytesToReadOnlyString(b: ByteArray): String = b.unsafeString()

/** StringToReadOnlyBytes returns bytes converted from given string (no copy: the bytes are the string's read-only memory, upstream's unsafe.Slice). */
fun stringToReadOnlyBytes(s: String): ByteArray = s.unsafeBytes()
