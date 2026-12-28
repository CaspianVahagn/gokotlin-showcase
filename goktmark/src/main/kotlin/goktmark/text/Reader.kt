package goktmark.text

import go.bytes.Buffer
import go.io.RuneReader
import go.regexp.Regexp
import go.unicode.utf8.decodeRune
import go.unicode.utf8.runeStart
import goktmark.util.RUNE_ERROR
import goktmark.util.b
import goktmark.util.indexByte
import goktmark.util.isBlank
import goktmark.util.isSpace
import goktmark.util.tabWidth

private const val INVALID_VALUE = -1

/** EOF indicates the end of file. */
const val EOF: Byte = -1 // 0xff

/** A Reader interface provides abstracted method for reading text. */
interface Reader : RuneReader {
    /** Source returns a source of the reader. */
    fun source(): ByteArray

    /** ResetPosition resets positions. */
    fun resetPosition()

    /** Peek returns a byte at current position without advancing the internal pointer. */
    fun peek(): Byte

    /** PeekLine returns the current line (null at the end of the input) and its position, without advancing the internal pointer. */
    fun peekLine(): Pair<ByteArray?, Segment>

    /** IsBlankLine returns true if the rest of the current line is blank. It is true at the end of the input. */
    fun isBlankLine(): Boolean

    /** PrecedingCharacter returns a character just before current internal pointer. */
    fun precedingCharacter(): Char

    /**
     * ValueBetween returns a MultiLineValue covering the given [start, stop) byte range within the source.
     *
     * Value will be decoded using the Decoder bound to this reader.
     */
    fun valueBetween(start: Int, stop: Int): MultiLineValue

    /** Decoder returns the Decoder bound to this reader. Values constructed from positions within this reader's source should be bound to this Decoder. */
    fun decoder(): Decoder

    /** LineOffset returns a distance from the line head to current position. */
    fun lineOffset(): Int

    /** Position returns current line number and position. */
    fun position(): Pair<Int, Segment>

    /** SetPosition sets current line number and position. */
    fun setPosition(line: Int, pos: Segment)

    /** SetPadding sets padding to the reader. */
    fun setPadding(v: Int)

    /** Advance advances the internal pointer. */
    fun advance(n: Int)

    /** AdvanceAndSetPadding advances the internal pointer and add padding to the reader. */
    fun advanceAndSetPadding(n: Int, padding: Int)

    /**
     * AdvanceToEOL advances the internal pointer to the end of line.
     * If the line ends with a newline, it will be included in the segment.
     * If the line ends with EOF, it will not be included in the segment.
     */
    fun advanceToEOL()

    /** AdvanceLine advances the internal pointer to the next line head. */
    fun advanceLine()

    /** SkipSpaces skips space characters and returns (segment, skipped characters, true) for a non-blank line. If it reaches EOF, the last is false. */
    fun skipSpaces(): Triple<Segment, Int, Boolean>

    /** SkipBlankLines skips blank lines and returns (segment, skipped lines, true) for a non-blank line. If it reaches EOF, the last is false. */
    fun skipBlankLines(): Triple<Segment, Int, Boolean>

    /** Match performs regular expression matching to current line. */
    fun match(reg: Regexp): Boolean

    /** FindSubMatch performs regular expression searching to current line; null if there is no match. */
    fun findSubMatch(reg: Regexp): List<ByteArray>?
}

private class BlankCache {
    var stop = 0
    var from = 0
    var next = 0

    fun isBlank(src: ByteArray, segStart: Int, segStop: Int): Boolean {
        if (stop != segStop || segStart < from || segStart > next) {
            var i = segStart
            while (i < segStop && isSpace(src[i])) {
                i++
            }
            stop = segStop
            from = segStart
            next = i
        }
        return next >= segStop
    }
}

private class ReaderImpl(
    private val source: ByteArray,
    private val decoder: Decoder,
) : Reader {
    private val sourceLength = source.size
    private var line = 0
    private var peekedLine: ByteArray? = null

    // pos is a Segment in upstream: a Kotlin Segment is immutable, so its four fields are kept here
    private var posStart = 0
    private var posStop = 0
    private var posPadding = 0
    private var posForceNewline = false
    private var head = 0
    private var lineOffset = 0
    private val blank = BlankCache()

    init {
        resetPosition()
    }

    override fun isBlankLine(): Boolean =
        posStart < 0 || posStart >= sourceLength || posStart >= posStop || blank.isBlank(source, posStart, posStop)

    override fun resetPosition() {
        line = -1
        head = 0
        lineOffset = -1
        advanceLine()
    }

    override fun source(): ByteArray = source

    override fun valueBetween(start: Int, stop: Int): MultiLineValue = newMultiLineValueFromIndex(Index(start, stop), decoder)

    override fun decoder(): Decoder = decoder

    override fun peek(): Byte {
        if (posStart >= 0 && posStart < sourceLength) {
            if (posPadding != 0) return ' '.b
            return source[posStart]
        }
        return EOF
    }

    override fun peekLine(): Pair<ByteArray?, Segment> {
        if (posStart >= 0 && posStart < sourceLength && posStart < posStop) {
            var l = peekedLine
            if (l == null) {
                l = segmentBytes(source, posStart, posStop, posPadding, posForceNewline)
                peekedLine = l
            }
            return l to pos()
        }
        return null to pos()
    }

    private fun pos(): Segment = Segment(posStart, posStop, posPadding, posForceNewline)

    // io.RuneReader interface.
    override fun readRune(): Pair<Char, Int> = readRuneReader(this)

    override fun lineOffset(): Int {
        if (lineOffset < 0) {
            var v = 0
            for (i in head until posStart) {
                if (source[i] == '\t'.b) {
                    v += tabWidth(v)
                } else {
                    v++
                }
            }
            lineOffset = v - posPadding
        }
        return lineOffset
    }

    override fun precedingCharacter(): Char {
        if (posStart <= 0) {
            if (posPadding != 0) return ' '
            return '\n'
        }
        var i = posStart - 1
        while (i >= 0) {
            if (runeStart(source[i].toUByte())) break
            i--
        }
        val (rn, _) = decodeRune(source.view(i))
        return rn
    }

    override fun advance(n: Int) {
        var n = n
        if (n < posStop - posStart && posPadding == 0) {
            // lineOffset (if already known) is updated incrementally instead of being recomputed from the line head on the next lineOffset call.
            if (lineOffset >= 0) {
                val advanced = source.view(posStart, posStart + n)
                if (indexByte(advanced, 0, '\t'.b) == -1) {
                    lineOffset += n
                } else {
                    for (c in advanced) {
                        if (c == '\t'.b) {
                            lineOffset += tabWidth(lineOffset)
                        } else {
                            lineOffset++
                        }
                    }
                }
            }
            posStart += n
            peekedLine = null
            return
        }
        peekedLine = null
        val l = sourceLength
        var lo = lineOffset
        while (n > 0 && posStart < l) {
            if (posPadding != 0) {
                posPadding--
                if (lo >= 0) {
                    lo++
                }
                n--
                continue
            }
            val c = source[posStart]
            if (c == '\n'.b) {
                advanceLine()
                lo = -1
                n--
                continue
            }
            if (lo >= 0) {
                if (c == '\t'.b) {
                    lo += tabWidth(lo)
                } else {
                    lo++
                }
            }
            posStart++
            n--
        }
        lineOffset = lo
    }

    override fun advanceAndSetPadding(n: Int, padding: Int) {
        advance(n)
        if (padding > posPadding) {
            setPadding(padding)
        }
    }

    override fun advanceToEOL() {
        if (posStart >= sourceLength) return

        val oldStart = posStart
        val oldPadding = posPadding
        var i = -1
        val peeked = peekedLine
        if (peeked != null) {
            posStart += peeked.size - posPadding - 1
            if (source[posStart] == '\n'.b) {
                i = 0
            }
        }
        if (i == -1) {
            i = indexByte(source, posStart, '\n'.b)
            if (i != -1) i -= posStart
        }
        peekedLine = null
        if (i != -1) {
            posStart += i
        } else {
            posStart = sourceLength
        }
        posPadding = 0
        if (posStart != oldStart || oldPadding != 0) {
            lineOffset = -1
        }
    }

    override fun advanceLine() {
        lineOffset = -1
        peekedLine = null
        posStart = posStop
        head = posStart
        if (posStart < 0 || posStart >= sourceLength) return
        posStop = sourceLength
        var i = 0
        if (source[posStart] != '\n'.b) {
            i = indexByte(source, posStart, '\n'.b)
            if (i != -1) i -= posStart
        }
        if (i != -1) {
            posStop = posStart + i + 1
        }
        line++
        posPadding = 0
    }

    override fun position(): Pair<Int, Segment> = line to pos()

    override fun setPosition(line: Int, pos: Segment) {
        lineOffset = -1
        this.line = line
        posStart = pos.start
        posStop = pos.stop
        posPadding = pos.padding
        posForceNewline = pos.forceNewline
        // upstream keeps peekedLine here
    }

    override fun setPadding(v: Int) {
        if (lineOffset >= 0) {
            lineOffset += posPadding - v
        }
        posPadding = v
    }

    override fun skipSpaces(): Triple<Segment, Int, Boolean> = skipSpacesReader(this)

    override fun skipBlankLines(): Triple<Segment, Int, Boolean> = skipBlankLinesReader(this)

    override fun match(reg: Regexp): Boolean = matchReader(this, reg)

    override fun findSubMatch(reg: Regexp): List<ByteArray>? = findSubMatchReader(this, reg)
}

/**
 * NewReader return a new Reader that can read UTF-8 bytes, decoding constructed Values using the given Decoder.
 * b need not be a Markdown document's source; it may be any byte slice, e.g. a substring extracted from a Value.
 */
fun newReader(b: ByteArray, decoder: Decoder): Reader = ReaderImpl(b, decoder)

/** A BlockReader interface is a reader that is optimized for Blocks. */
interface BlockReader : Reader {
    /** Reset resets current state and sets new segments to the reader. */
    fun reset(segs: List<Segment>)
}

private class BlockReaderImpl(
    private val source: ByteArray,
    private val decoder: Decoder,
) : BlockReader {
    // upstream's segment slice: the node's own list (resetTo, as Go shares the slice) or a copy of a list of Segments (reset)
    private var segments: SegmentList = NO_SEGMENTS
    private var line = 0
    private var posStart = 0
    private var posStop = 0
    private var posPadding = 0
    private var posForceNewline = false
    private var head = 0
    private var last = 0
    private var lineOffset = 0
    private val blank = BlankCache()

    override fun resetPosition() {
        line = -1
        head = 0
        last = 0
        lineOffset = -1
        posStart = -1
        posStop = -1
        posPadding = 0
        if (segments.size > 0) {
            last = segments.stop(segments.size - 1)
        }
        advanceLine()
    }

    override fun reset(segs: List<Segment>) {
        segments = segmentListOf(segs)
        resetPosition()
    }

    /** [reset] to segments held as ints, without copying them (the parser hands over a block's own list). */
    fun resetTo(segs: SegmentList) {
        segments = segs
        resetPosition()
    }

    override fun source(): ByteArray = source

    override fun valueBetween(start: Int, stop: Int): MultiLineValue {
        val builder = ValueBuilder()
        builder.decoder(decoder)
        for (i in 0 until segments.size) {
            // the part of segment i in [start, stop) (the builder keeps only start and stop of a segment)
            if (segments.stop(i) <= start) continue
            if (segments.start(i) >= stop) break
            builder.addIndex(Index(maxOf(segments.start(i), start), minOf(segments.stop(i), stop)))
        }
        return builder.buildMultiLine()
    }

    /** `valueBetween(start, stop).bytes(source)`: a view when the range lies in one segment, no value made. */
    fun bytesBetween(start: Int, stop: Int): ByteArray {
        var from = -1
        var to = -1
        for (i in 0 until segments.size) {
            if (segments.stop(i) <= start) continue
            if (segments.start(i) >= stop) break
            if (from != -1) return valueBetween(start, stop).bytes(source)
            from = maxOf(segments.start(i), start)
            to = minOf(segments.stop(i), stop)
        }
        if (from == -1) return valueBetween(start, stop).bytes(source)
        return source.view(from, to)
    }

    override fun decoder(): Decoder = decoder

    // io.RuneReader interface.
    override fun readRune(): Pair<Char, Int> = readRuneReader(this)

    override fun precedingCharacter(): Char {
        if (posPadding != 0) return ' '
        if (segments.size < 1) return '\n'
        if (line == 0 && posStart <= segments.start(0)) return '\n'
        val l = source.size
        var i = posStart - 1
        while (i < l && i >= 0) {
            if (runeStart(source[i].toUByte())) break
            i--
        }
        if (i < 0 || i >= l) return '\n'
        val (rn, _) = decodeRune(source.view(i))
        return rn
    }

    override fun lineOffset(): Int {
        if (lineOffset < 0) {
            var v = 0
            for (i in head until posStart) {
                if (source[i] == '\t'.b) {
                    v += tabWidth(v)
                } else {
                    v++
                }
            }
            lineOffset = v - posPadding
        }
        return lineOffset
    }

    override fun peek(): Byte {
        if (line < segments.size && posStart >= 0 && posStart < last) {
            if (posPadding != 0) return ' '.b
            return source[posStart]
        }
        return EOF
    }

    override fun isBlankLine(): Boolean =
        line >= segments.size || posStart < 0 || posStart >= last || blank.isBlank(source, posStart, posStop)

    override fun peekLine(): Pair<ByteArray?, Segment> {
        if (line < segments.size && posStart >= 0 && posStart < last) {
            return segmentBytes(source, posStart, posStop, posPadding, posForceNewline) to pos()
        }
        return null to pos()
    }

    private fun pos(): Segment = Segment(posStart, posStop, posPadding, posForceNewline)

    override fun advance(n: Int) {
        var left = n
        if (n < posStop - posStart && posPadding == 0) {
            // The advanced range contains no tab, so lineOffset (if already known) can be updated by exactly n instead of
            // being invalidated and recomputed from the line head on the next lineOffset call.
            if (lineOffset >= 0) {
                if (indexByte(source.view(posStart, posStart + n), 0, '\t'.b) == -1) {
                    lineOffset += n
                } else {
                    lineOffset = -1
                }
            }
            posStart += n
            return
        }

        lineOffset = -1
        while (left > 0) {
            if (posPadding != 0) {
                posPadding--
                left--
                continue
            }
            if (posStart >= posStop - 1 && posStop < last) {
                advanceLine()
                left--
                continue
            }
            posStart++
            left--
        }
    }

    override fun advanceAndSetPadding(n: Int, padding: Int) {
        advance(n)
        if (padding > posPadding) {
            setPadding(padding)
        }
    }

    override fun advanceToEOL() {
        lineOffset = -1
        posPadding = 0
        val c = source[posStop - 1]
        if (c == '\n'.b) {
            posStart = posStop - 1
        } else {
            posStart = posStop
        }
    }

    override fun advanceLine() {
        // setPosition(line + 1, Segment(INVALID_VALUE, INVALID_VALUE)) without the Segment
        lineOffset = -1
        line++
        if (line < segments.size) {
            head = segments.start(line)
            setPos(line)
        }
        head = posStart
    }

    override fun position(): Pair<Int, Segment> = line to pos()

    override fun setPosition(line: Int, pos: Segment) {
        lineOffset = -1
        this.line = line
        if (pos.start == INVALID_VALUE) {
            if (this.line < segments.size) {
                head = segments.start(line)
                setPos(line)
            }
        } else {
            posStart = pos.start
            posStop = pos.stop
            posPadding = pos.padding
            posForceNewline = pos.forceNewline
            if (this.line < segments.size) {
                head = segments.start(line)
            }
        }
    }

    /** The position at the start of segment [i]. */
    private fun setPos(i: Int) {
        posStart = segments.start(i)
        posStop = segments.stop(i)
        posPadding = segments.padding(i)
        posForceNewline = segments.forceNewline(i)
    }

    override fun setPadding(v: Int) {
        lineOffset = -1
        posPadding = v
    }

    override fun skipSpaces(): Triple<Segment, Int, Boolean> = skipSpacesReader(this)

    override fun skipBlankLines(): Triple<Segment, Int, Boolean> = skipBlankLinesReader(this)

    override fun match(reg: Regexp): Boolean = matchReader(this, reg)

    override fun findSubMatch(reg: Regexp): List<ByteArray>? = findSubMatchReader(this, reg)
}

private val NO_SEGMENTS = SegmentList()

/** `r.reset(segs.toList())` without the Segment objects where [r] is this package's BlockReader. */
internal fun resetBlockReader(r: BlockReader, segs: SegmentList) {
    if (r is BlockReaderImpl) r.resetTo(segs) else r.reset(segs.toList())
}

/** `r.valueBetween(start, stop).bytes(r.source())` without making the value where the range is one piece of the source. */
internal fun bytesBetween(r: Reader, start: Int, stop: Int): ByteArray = when (r) {
    is BlockReaderImpl -> r.bytesBetween(start, stop)
    is ReaderImpl -> r.source().view(start, stop)
    else -> r.valueBetween(start, stop).bytes(r.source())
}

/** NewBlockReader returns a new BlockReader, decoding constructed Values using the given Decoder. */
fun newBlockReader(source: ByteArray, segs: List<Segment>?, decoder: Decoder): BlockReader {
    val r = BlockReaderImpl(source, decoder)
    if (segs != null) {
        r.reset(segs)
    }
    return r
}

private fun skipBlankLinesReader(r: Reader): Triple<Segment, Int, Boolean> {
    var lines = 0
    while (true) {
        val (line, seg) = r.peekLine()
        if (line == null) return Triple(seg, lines, false)
        if (isBlank(line)) {
            lines++
            r.advanceLine()
        } else {
            return Triple(seg, lines, true)
        }
    }
}

private fun skipSpacesReader(r: Reader): Triple<Segment, Int, Boolean> {
    var chars = 0
    while (true) {
        val (line, seg) = r.peekLine()
        if (line == null) return Triple(seg, chars, false)
        var i = 0
        while (i < line.size && isSpace(line[i])) {
            i++
        }
        if (i > 0) {
            r.advance(i)
            chars += i
        }
        if (i < line.size) return Triple(seg.withStart(seg.start + i + 1), chars, true)
    }
}

/** The submatch indices of reg in the current line if the match ends before the end of the line, otherwise null. */
private fun matchesWithinLine(line: ByteArray, reg: Regexp): List<Int>? {
    val loc = reg.findSubmatchIndex(line)
    if (loc.isNotEmpty() && loc[1] < line.size) return loc
    return null
}

private fun matchReader(r: Reader, reg: Regexp): Boolean {
    val (line, _) = r.peekLine()
    if (line != null) {
        val loc = matchesWithinLine(line, reg)
        if (loc != null) {
            r.advance(loc[1] - loc[0])
            return true
        }
    }
    val (oldline, oldseg) = r.position()
    val match = reg.findReaderSubmatchIndex(r)
    r.setPosition(oldline, oldseg)
    if (match.isEmpty()) return false
    r.advance(match[1] - match[0])
    return true
}

private fun findSubMatchReader(r: Reader, reg: Regexp): List<ByteArray>? {
    val (line, _) = r.peekLine()
    if (line != null) {
        val loc = matchesWithinLine(line, reg)
        if (loc != null) {
            val result = ArrayList<ByteArray>(loc.size / 2)
            var i = 0
            while (i < loc.size - 1) {
                if (loc[i] < 0) {
                    result.add(ByteArray(0))
                } else {
                    result.add(line.view(loc[i], loc[i + 1]))
                }
                i += 2
            }
            r.advance(loc[1] - loc[0])
            return result
        }
    }
    val (oldLine, oldSeg) = r.position()
    val match = reg.findReaderSubmatchIndex(r)
    r.setPosition(oldLine, oldSeg)
    if (match.isEmpty()) return null
    val bb = Buffer()
    bb.grow(match[1] - match[0])
    var i = 0
    while (i < match[1]) {
        val (rn, size) = readRuneReader(r)
        i += size
        bb.writeRune(rn)
    }
    val bs = bb.bytes()
    val result = ArrayList<ByteArray>()
    i = 0
    while (i < match.size - 1) {
        if (match[i] < 0) {
            result.add(ByteArray(0))
        } else {
            result.add(bs.view(match[i], match[i + 1]))
        }
        i += 2
    }

    r.setPosition(oldLine, oldSeg)
    r.advance(match[1] - match[0])
    return result
}

/** Thrown by readRune at the end of the input (Go's io.EOF): the regexp package takes any error from a RuneReader as the end of the text. */
private class EndOfInput : Exception("EOF")

private fun readRuneReader(r: Reader): Pair<Char, Int> {
    val (line, _) = r.peekLine()
    if (line == null) throw EndOfInput()
    val (rn, size) = decodeRune(line)
    if (rn == RUNE_ERROR) throw EndOfInput()
    r.advance(size)
    return Pair(rn, size)
}
