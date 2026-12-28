package goktmark.parser

import go.io.Writer
import goktmark.ast.CodeSpan
import goktmark.ast.Node
import goktmark.ast.Text
import goktmark.text.Index
import goktmark.text.Reader
import goktmark.text.newSingleLineValueFromSegment
import goktmark.text.Value
import goktmark.text.ValueBuilder
import goktmark.util.b
import goktmark.util.indexByte
import goktmark.util.isBlank

private class CodeSpanParser : InlineParser {
    override fun trigger(): ByteArray = byteArrayOf('`'.b)

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        val (firstLine0, startSegment) = block.peekLine()
        var opener = 0
        while (firstLine0 != null && opener < firstLine0.size && firstLine0[opener] == '`'.b) {
            opener++
        }
        block.advance(opener)
        val (l, pos) = block.position()
        val builder = ValueBuilder()
        // firstLine is true while no line has been skipped yet (i.e. we are still looking at the line right after the opener). The
        // overwhelmingly common case is a closer found on this very line, e.g. `code`; that case is handled without ever touching
        // the ValueBuilder, avoiding the allocation multiLineCodeSpanValue would otherwise require.
        var firstLine = true
        while (true) {
            val (line, segment) = block.peekLine()
            if (line == null) {
                block.setPosition(l, pos)
                return Text(newSingleLineValueFromSegment(startSegment.withStop(startSegment.start + opener), block.decoder()))
            }
            var i = 0
            while (i < line.size) {
                val c = line[i]
                if (c == '`'.b) {
                    val oldi = i
                    while (i < line.size && line[i] == '`'.b) {
                        i++
                    }
                    val closure = i - oldi
                    if (closure == opener && (i >= line.size || line[i] != '`'.b)) {
                        block.advance(i)
                        if (firstLine) return CodeSpan(SingleLineCodeSpanValue(segment.start, segment.start + i - closure))
                        val index = Index(segment.start, segment.start + i - closure)
                        if (!index.isEmpty()) {
                            builder.addIndex(index)
                        }
                        builder.decoder(null)
                        val value = builder.buildMultiLine()
                        return CodeSpan(MultiLineCodeSpanValue(value.indices()))
                    }
                }
                i++
            }
            builder.addSegment(segment)
            block.advanceLine()
            firstLine = false
        }
    }
}

private val defaultCodeSpanParser: InlineParser = CodeSpanParser()

/** NewCodeSpanParser return a new InlineParser that parses inline codes surrounded by '`' . */
fun newCodeSpanParser(): InlineParser = defaultCodeSpanParser

/**
 * singleLineCodeSpanValue is a [Value] implementation for inline code spans.
 *
 * This Value normalizes the value of inline code spans by trimming leading and trailing spaces and replacing newlines with spaces,
 * as per the CommonMark specification.
 */
private value class SingleLineCodeSpanValue(private val start: Int, private val stop: Int) : Value {
    override fun index(): Index = Index(start, stop)

    override fun indices(): List<Index> = listOf(index())

    override fun isEmpty(): Boolean = start >= stop

    override fun isOwned(): Boolean = false

    override fun value(source: ByteArray): String {
        val b = normalizedBytes(source) ?: return ""
        return b.unsafeString()
    }

    override fun writeTo(w: Writer, source: ByteArray): Int {
        val t = trimmedStart(source)
        val b = source.view(t, trimmedStop(source, t))
        if (b.size == 0) return 0
        return writeNewlinesWithSpaces(w, b)
    }

    override fun bytes(source: ByteArray): ByteArray = source.view(start, stop)

    private fun normalizedBytes(source: ByteArray): ByteArray? {
        val t = trimmedStart(source)
        val b = source.view(t, trimmedStop(source, t))
        if (b.size == 0) return null
        return replaceNewlinesWithSpaces(b)
    }

    override fun str(source: ByteArray): String = bytes(source).unsafeString()

    private fun shouldTrimSpaces(source: ByteArray): Boolean {
        val b = source.view(start, stop)
        if (b.size < 2) return false
        if (isBlank(b)) return false
        return isSpaceOrNewline(b[0]) && isSpaceOrNewline(b[b.size - 1])
    }

    /** The start of upstream's trimmedIndex. */
    private fun trimmedStart(source: ByteArray): Int = if (shouldTrimSpaces(source)) start + 1 else start

    /** The stop of upstream's trimmedIndex, given its start [t]. */
    private fun trimmedStop(source: ByteArray, t: Int): Int = if (t != start && stop > start) stop - 1 else stop
}

/**
 * multiLineCodeSpanValue is a [Value] implementation for inline code spans.
 *
 * This Value normalizes the value of inline code spans by trimming leading and trailing spaces and replacing newlines with spaces,
 * as per the CommonMark specification.
 */
private class MultiLineCodeSpanValue(private val indices: List<Index>) : Value {
    override fun index(): Index = if (indices.size > 0) indices[0] else Index(0, 0)

    override fun indices(): List<Index> = indices

    override fun isEmpty(): Boolean {
        for (idx in indices) {
            if (idx.start < idx.stop) return false
        }
        return true
    }

    override fun isOwned(): Boolean = false

    override fun value(source: ByteArray): String {
        val b = normalizedBytes(source) ?: return ""
        return b.unsafeString()
    }

    override fun writeTo(w: Writer, source: ByteArray): Int {
        val indices = trimmedIndices(source)
        if (indices.size == 0) return 0
        if (indices.size == 1) return writeNewlinesWithSpaces(w, source.view(indices[0].start, indices[0].stop))
        var n = 0
        for (idx in indices) {
            n += writeNewlinesWithSpaces(w, source.view(idx.start, idx.stop))
        }
        return n
    }

    override fun bytes(source: ByteArray): ByteArray {
        if (indices.size == 0) return EMPTY_BYTES
        if (indices.size == 1) return source.view(indices[0].start, indices[0].stop)
        val buf = ByteBuilder()
        for (idx in indices) {
            buf.append(source, idx.start, idx.stop)
        }
        return buf.bytes()
    }

    private fun normalizedBytes(source: ByteArray): ByteArray? {
        val indices = trimmedIndices(source)
        if (indices.size == 0) return null
        if (indices.size == 1) return replaceNewlinesWithSpaces(source.view(indices[0].start, indices[0].stop))
        val buf = ByteBuilder()
        for (idx in indices) {
            buf.append(replaceNewlinesWithSpaces(source.view(idx.start, idx.stop)))
        }
        return buf.bytes()
    }

    override fun str(source: ByteArray): String = bytes(source).unsafeString()

    private fun shouldTrimSpaces(source: ByteArray): Boolean {
        val indices = indices
        if (indices.size == 0) return false
        if (indices.size == 1) {
            val b = source.view(indices[0].start, indices[0].stop)
            if (b.size < 2) return false
            if (isBlank(b)) return false
            return isSpaceOrNewline(b[0]) && isSpaceOrNewline(b[b.size - 1])
        }
        val first = source.view(indices[0].start, indices[0].stop)
        val last = source.view(indices[indices.size - 1].start, indices[indices.size - 1].stop)
        if (first.size < 1 || last.size < 1) return false
        var hasNonBlank = false
        for (index in indices) {
            if (!isBlank(source.view(index.start, index.stop))) {
                hasNonBlank = true
                break
            }
        }
        if (!hasNonBlank) return false
        return isSpaceOrNewline(first[0]) && isSpaceOrNewline(last[last.size - 1])
    }

    private fun trimmedIndices(source: ByteArray): List<Index> {
        if (shouldTrimSpaces(source)) {
            val trimmed = ArrayList(indices)
            if (trimmed.size == 1) {
                val start = trimmed[0].start + 1
                var stop = trimmed[0].stop
                if (stop > start) {
                    stop--
                }
                trimmed[0] = Index(start, stop)
            } else if (trimmed.size > 1) {
                trimmed[0] = Index(trimmed[0].start + 1, trimmed[0].stop)
                val last = trimmed.size - 1
                if (trimmed[last].stop > trimmed[last].start) {
                    trimmed[last] = Index(trimmed[last].start, trimmed[last].stop - 1)
                }
            }
            return trimmed
        }
        return indices
    }
}

private fun isSpaceOrNewline(c: Byte): Boolean = c == ' '.b || c == '\n'.b

/** `bytes.ReplaceAll(b, "\n", " ")`: always a copy. */
private fun replaceNewlinesWithSpaces(b: ByteArray): ByteArray {
    val r = b.copyOf()
    for (i in 0 until r.size) {
        if (r[i] == '\n'.b) {
            r[i] = ' '.b
        }
    }
    return r
}

private val SPACE = byteArrayOf(' '.b)

private fun writeNewlinesWithSpaces(w: Writer, bytes: ByteArray): Int {
    var b = bytes
    if (indexByte(b, 0, '\n'.b) == -1) return w.write(b)
    var written = 0
    while (true) {
        val i = indexByte(b, 0, '\n'.b)
        if (i == -1) {
            written += w.write(b)
            return written
        }
        written += w.write(b.view(0, i))
        written += w.write(SPACE)
        b = b.view(i + 1)
    }
}
