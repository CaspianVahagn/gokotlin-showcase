package goktmark.parser

import goktmark.ast.Node
import goktmark.ast.RawHTML
import goktmark.text.IdentityDecoder
import goktmark.text.Index
import goktmark.text.MultiLineValue
import goktmark.text.Reader
import goktmark.text.newMultiLineValueFromIndices
import goktmark.util.b
import goktmark.util.isAlphaNumeric

private val closeProcessingInstructionCacheKey = newContextKey()
private val closeDeclCacheKey = newContextKey()
private val closeCDATACacheKey = newContextKey()
private val closeCommentCacheKey = newContextKey()

private val openProcessingInstruction = "<?".toByteArray()
private val closeProcessingInstruction = "?>".toByteArray()
private val openCDATA = "<![CDATA[".toByteArray()
private val closeCDATA = "]]>".toByteArray()
private val closeDecl = ">".toByteArray()
private val emptyComment1 = "<!-->".toByteArray()
private val emptyComment2 = "<!--->".toByteArray()
private val openComment = "<!--".toByteArray()
private val closeComment = "-->".toByteArray()

private fun hasPrefix(b: ByteArray, prefix: ByteArray): Boolean = go.bytes.hasPrefix(b, prefix)

/** `bytes.Index(b, sep)`. */
private fun indexOf(b: ByteArray, sep: ByteArray): Int = go.bytes.index(b, sep)

private fun rawHTML(indices: List<Index>): RawHTML = RawHTML(newMultiLineValueFromIndices(indices, IdentityDecoder))

private fun rawHTML(start: Int, stop: Int): RawHTML = RawHTML(MultiLineValue(IdentityDecoder, "", start, stop, null))

private class RawHTMLParser : InlineParser {
    override fun trigger(): ByteArray = byteArrayOf('<'.b)

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        val (peeked, _) = block.peekLine()
        val line = peeked ?: EMPTY_BYTES
        if (line.size > 1 && isAlphaNumeric(line[1])) return parseTag(true, block)
        if (line.size > 2 && line[1] == '/'.b && isAlphaNumeric(line[2])) return parseTag(false, block)
        if (hasPrefix(line, openComment)) return parseComment(block, pc)
        if (hasPrefix(line, openProcessingInstruction)) {
            return parseUntil(block, closeProcessingInstruction, closeProcessingInstructionCacheKey, pc)
        }
        if (line.size > 2 && line[1] == '!'.b && (line[2] >= 'A'.b && line[2] <= 'Z'.b || line[2] >= 'a'.b && line[2] <= 'z'.b)) {
            return parseUntil(block, closeDecl, closeDeclCacheKey, pc)
        }
        if (hasPrefix(line, openCDATA)) return parseUntil(block, closeCDATA, closeCDATACacheKey, pc)
        return null
    }

    private fun parseComment(block: Reader, pctx: Context): Node? {
        val (savedLine, savedSegment) = block.position()
        val (firstLine, firstSegment) = block.peekLine()
        var line = firstLine ?: EMPTY_BYTES
        var segment = firstSegment
        if (hasPrefix(line, emptyComment1)) {
            val stop = segment.start + emptyComment1.size
            block.advance(emptyComment1.size)
            return rawHTML(segment.start, stop)
        }
        if (hasPrefix(line, emptyComment2)) {
            val stop = segment.start + emptyComment2.size
            block.advance(emptyComment2.size)
            return rawHTML(segment.start, stop)
        }
        val cache = pctx.computeIfAbsent(closeCommentCacheKey) { PosCache() } as PosCache
        if (segment.start < cache.pos) return null
        var offset = openComment.size
        line = line.view(offset)
        val indices = ArrayList<Index>()
        var lastStop = 0
        while (true) {
            val index = indexOf(line, closeComment)
            if (index > -1) {
                val stop = segment.start + offset + index + closeComment.size
                indices.add(Index(segment.start, stop))
                block.advance(offset + index + closeComment.size)
                return rawHTML(indices)
            }
            offset = 0
            indices.add(Index(segment.start, segment.stop))
            lastStop = segment.stop
            block.advanceLine()
            val (nextLine, nextSegment) = block.peekLine()
            if (nextLine == null) break
            line = nextLine
            segment = nextSegment
        }
        cache.pos = lastStop
        block.setPosition(savedLine, savedSegment)
        return null
    }

    private fun parseUntil(block: Reader, closer: ByteArray, ck: ContextKey, pctx: Context): Node? {
        val (savedLine, savedSegment) = block.position()
        val indices = ArrayList<Index>()
        val cache = pctx.computeIfAbsent(ck) { PosCache() } as PosCache
        var lastStop = 0
        while (true) {
            val (line, segment) = block.peekLine()
            if (line == null) break
            if (segment.start < cache.pos) break
            val index = indexOf(line, closer)
            if (index > -1) {
                val stop = segment.start + index + closer.size
                indices.add(Index(segment.start, stop))
                block.advance(index + closer.size)
                return rawHTML(indices)
            }
            indices.add(Index(segment.start, segment.stop))
            lastStop = segment.stop
            block.advanceLine()
        }
        cache.pos = maxOf(cache.pos, lastStop)
        block.setPosition(savedLine, savedSegment)
        return null
    }

    /** [open]: upstream's scanOpenTag, otherwise scanCloseTag. */
    private fun parseTag(open: Boolean, block: Reader): Node? {
        val (sline, ssegment) = block.position()
        val scanned = if (open) scanOpenTag(block) else scanCloseTag(block)
        if (!scanned) return null
        val (eline, esegment) = block.position()
        block.setPosition(sline, ssegment)
        val indices = ArrayList<Index>()
        while (true) {
            val (line, segment) = block.peekLine()
            if (line == null) break
            val (l, _) = block.position()
            var start = segment.start
            if (l == sline) {
                start = ssegment.start
            }
            var end = segment.stop
            if (l == eline) {
                end = esegment.start
            }
            indices.add(Index(start, end))
            if (l == eline) {
                block.advance(end - start)
                break
            }
            block.advanceLine()
        }
        return rawHTML(indices)
    }
}

private val defaultRawHTMLParser: InlineParser = RawHTMLParser()

/** NewRawHTMLParser return a new InlineParser that can parse inline htmls. */
fun newRawHTMLParser(): InlineParser = defaultRawHTMLParser

private fun scanOpenTag(r: Reader): Boolean {
    val (line, pos) = r.position()
    if (r.peek() != '<'.b) return false
    r.advance(1)
    if (!scanTagNameReader(r)) {
        r.setPosition(line, pos)
        return false
    }
    scanHTMLAttributesReader(r)
    skipAttrSeparatorsReader(r)
    if (r.peek() == '/'.b) {
        r.advance(1)
    }
    if (r.peek() != '>'.b) {
        r.setPosition(line, pos)
        return false
    }
    r.advance(1)
    return true
}

private fun scanCloseTag(r: Reader): Boolean {
    val (line, pos) = r.position()
    if (r.peek() != '<'.b) return false
    r.advance(1)
    if (r.peek() != '/'.b) {
        r.setPosition(line, pos)
        return false
    }
    r.advance(1)
    if (!scanTagNameReader(r)) {
        r.setPosition(line, pos)
        return false
    }
    skipAttrSeparatorsReader(r)
    if (r.peek() != '>'.b) {
        r.setPosition(line, pos)
        return false
    }
    r.advance(1)
    return true
}
