package goktmark.text

import go.io.Writer
import gokotlin.GoName
import goktmark.util.b
import goktmark.util.bytesToReadOnlyString
import goktmark.util.isSpace
import goktmark.util.stringToReadOnlyBytes
import goktmark.util.trimLeftSpaceLength
import goktmark.util.trimRightSpaceLength

/**
 * An Index represents a position range in a source byte slice.
 * Unlike Segment, Index does not carry parsing metadata such as Padding or ForceNewline.
 */
value class Index(val start: Int, val stop: Int) {
    /** IsEmpty returns true if this index is empty, otherwise false. */
    fun isEmpty(): Boolean = start >= stop
}

/** NewIndexFromSegment returns a new Index derived from the given Segment, dropping any padding and ignoring ForceNewline. */
fun indexFromSegment(seg: Segment): Index = Index(seg.start, seg.stop)

/** A Value represents an inline value. */
interface Value {
    /** Value returns the decoded string representation of this value. */
    fun value(source: ByteArray): String

    /** Bytes returns the source byte slice corresponding to this value. */
    fun bytes(source: ByteArray): ByteArray

    /** Str returns the string representation of this value. */
    fun str(source: ByteArray): String

    /** IsOwned returns true if this value is an owned string not derived from the source byte slice. */
    fun isOwned(): Boolean

    /** IsEmpty returns true if this value is empty, otherwise false. */
    fun isEmpty(): Boolean

    /**
     * Index returns the source position of this value.
     *
     * The result is meaningful only when IsOwned() returns false.
     * If Value is backed by multiple source positions, Index returns the first position.
     */
    fun index(): Index

    /**
     * Indices returns the list of Index values in this value.
     *
     * The result is meaningful only when IsOwned() returns false.
     */
    fun indices(): List<Index>

    /** WriteTo writes the value to the given buffer, using the [Value].value; it returns the number of bytes written. */
    fun writeTo(w: Writer, source: ByteArray): Int
}

/**
 * A SingleLineValue holds a single-line inline value that is either an owned string or a position range within a source byte slice.
 * Use SingleLineValue for data that must not contain newlines per the CommonMark spec (e.g. link destinations, fenced code block info strings).
 *
 * A Go struct value, as upstream's: a Text holds it in a field. Upstream's value has an Index field; here its two
 * ints are [start] and [stop]. `SingleLineValue()` is Go's zero value: owned and empty.
 */
value class SingleLineValue(
    val decoder: Decoder? = null,
    val s: String = "",
    val start: Int = 0,
    val stop: Int = 0,
) : Value {
    private fun decoderOrDefault(): Decoder = decoder ?: IdentityDecoder

    /** Value implements [Value].value. */
    override fun value(source: ByteArray): String = bytesToReadOnlyString(decoded(source))

    /** The bytes of [value] before they become a string: a view of the source when there is nothing to decode. */
    internal fun decoded(source: ByteArray): ByteArray = decoderOrDefault().decode(bytes(source))

    /** WriteTo implements [Value].writeTo. */
    override fun writeTo(w: Writer, source: ByteArray): Int = decoderOrDefault().decodeTo(w, bytes(source))

    /** Bytes implements [Value].bytes. */
    override fun bytes(source: ByteArray): ByteArray = if (isOwned()) stringToReadOnlyBytes(s) else source.view(start, stop)

    /** Str implements [Value].str. */
    override fun str(source: ByteArray): String = if (isOwned()) s else source.unsafeString(start, stop)

    /** IsOwned implements [Value].isOwned. */
    override fun isOwned(): Boolean = start == 0 && stop == 0

    /** IsEmpty implements [Value].isEmpty. */
    override fun isEmpty(): Boolean = if (isOwned()) s == "" else start >= stop

    /** Index implements [Value].index. */
    override fun index(): Index = Index(start, stop)

    /** Indices implements [Value].indices. */
    override fun indices(): List<Index> = listOf(Index(start, stop))

    /**
     * WithStop returns a new SingleLineValue with the same start index but a different stop index.
     * This method throws if the value is owned.
     */
    fun withStop(stop: Int): SingleLineValue {
        if (isOwned()) throw IllegalStateException("cannot set stop on owned value")
        return SingleLineValue(decoder, "", start, stop)
    }
}

/** NewSingleLineValue (generic upstream) returns a Value from the given string, bound to the given Decoder. */
@GoName("SingleLineValueOfString")
fun singleLineValueOf(v: String, decoder: Decoder?): SingleLineValue = newSingleLineValueFromString(v, decoder)

/** NewSingleLineValue (generic upstream) returns a Value from the given bytes, bound to the given Decoder. */
@GoName("SingleLineValueOfBytes")
fun singleLineValueOf(v: ByteArray, decoder: Decoder?): SingleLineValue = newSingleLineValueFromString(bytesToReadOnlyString(v), decoder)

/** NewSingleLineValue (generic upstream) returns a Value from the given Index, bound to the given Decoder. */
@GoName("SingleLineValueOfIndex")
fun singleLineValueOf(v: Index, decoder: Decoder?): SingleLineValue = newSingleLineValueFromIndex(v, decoder)

/** NewSingleLineValueFromIndex returns a Value backed by a source position, bound to the given Decoder. */
fun newSingleLineValueFromIndex(i: Index, decoder: Decoder?): SingleLineValue = SingleLineValue(decoder, "", i.start, i.stop)

/** NewSingleLineValueFromSegment returns a Value backed by a source position derived from the given Segment, bound to the given Decoder. */
fun newSingleLineValueFromSegment(seg: Segment, decoder: Decoder?): SingleLineValue = SingleLineValue(decoder, "", seg.start, seg.stop)

/**
 * NewSingleLineValueFromString returns a Value backed by an owned string, bound to the given Decoder.
 * This function does not check whether the string contains newlines; it is the caller's responsibility to ensure that the string is single-line.
 *
 * [ValueBuilder.build] will automatically choose between [SingleLineValue] and [MultiLineValue] based on the presence of newlines in the string.
 */
fun newSingleLineValueFromString(s: String, decoder: Decoder?): SingleLineValue = SingleLineValue(decoder, s, 0, 0)

private fun contiguousStop(indices: List<Index>): Int {
    // the stop of the last index if the indices are contiguous, otherwise -1
    var stop = indices[0].stop
    for (k in 1 until indices.size) {
        if (indices[k].start != stop) return -1
        stop = indices[k].stop
    }
    return stop
}

/**
 * A MultiLineValue holds a potentially multiline inline value that is either an owned string or a set of source position ranges.
 * Use MultiLineValue for data that may span multiple lines per the CommonMark spec (e.g. link labels).
 *
 * When constructing the byte value from source positions, the ranges are simply concatenated verbatim; no newline folding or other transformation is applied.
 *
 * Upstream's `index [1]Index` is [start] and [stop] here (see [SingleLineValue]); [indexList] is set when there are several ranges.
 * `MultiLineValue()` is Go's zero value: owned and empty.
 */
class MultiLineValue(
    val decoder: Decoder? = null,
    val s: String = "",
    val start: Int = 0,
    val stop: Int = 0,
    private val indexList: List<Index>? = null,
) : Value {
    private fun decoderOrDefault(): Decoder = decoder ?: IdentityDecoder

    private fun hasSingleIndex(): Boolean = start != 0 || stop != 0

    /** Value implements [Value].value. */
    override fun value(source: ByteArray): String {
        val d = decoderOrDefault()
        if (isOwned()) return bytesToReadOnlyString(d.decode(stringToReadOnlyBytes(s)))
        if (hasSingleIndex()) return bytesToReadOnlyString(d.decode(source.view(start, stop)))
        val indices = indexList!!
        if (indices.isEmpty()) return ""
        if (indices.size == 1) return bytesToReadOnlyString(d.decode(source.view(indices[0].start, indices[0].stop)))
        val contiguous = contiguousStop(indices)
        if (contiguous != -1) return bytesToReadOnlyString(d.decode(source.view(indices[0].start, contiguous)))
        val b = ByteBuilder()
        for (idx in indices) {
            b.append(d.decode(source.view(idx.start, idx.stop)))
        }
        return bytesToReadOnlyString(b.bytes())
    }

    /** WriteTo implements [Value].writeTo. */
    override fun writeTo(w: Writer, source: ByteArray): Int {
        if (isOwned()) return decoderOrDefault().decodeTo(w, stringToReadOnlyBytes(s))
        if (hasSingleIndex()) return decoderOrDefault().decodeTo(w, source.view(start, stop))
        val indices = indexList!!
        if (indices.isEmpty()) return 0
        if (indices.size == 1) return decoderOrDefault().decodeTo(w, source.view(indices[0].start, indices[0].stop))
        var n = 0
        val d = decoderOrDefault()
        for (idx in indices) {
            n += d.decodeTo(w, source.view(idx.start, idx.stop))
        }
        return n
    }

    /** Bytes implements [Value].bytes. */
    override fun bytes(source: ByteArray): ByteArray {
        if (isOwned()) return stringToReadOnlyBytes(s)
        if (hasSingleIndex()) return source.view(start, stop)
        val indices = indexList!!
        if (indices.isEmpty()) return ByteArray(0)
        if (indices.size == 1) return source.view(indices[0].start, indices[0].stop)
        val buf = ByteBuilder()
        for (idx in indices) {
            buf.append(source, idx.start, idx.stop)
        }
        return buf.bytes()
    }

    /** Str implements [Value].str. */
    override fun str(source: ByteArray): String = if (isOwned()) s else bytesToReadOnlyString(bytes(source))

    /** IsOwned implements [Value].isOwned. */
    override fun isOwned(): Boolean = indexList == null && start == 0 && stop == 0

    /** IsEmpty implements [Value].isEmpty. */
    override fun isEmpty(): Boolean {
        if (isOwned()) return s == ""
        if (hasSingleIndex()) return start >= stop
        for (idx in indexList!!) {
            if (idx.start < idx.stop) return false
        }
        return true
    }

    /** Index implements [Value].index. */
    override fun index(): Index {
        if (hasSingleIndex()) return Index(start, stop)
        val indices = indexList
        if (indices != null && indices.isNotEmpty()) return indices[0]
        return Index(0, 0)
    }

    /** Indices implements [Value].indices. */
    override fun indices(): List<Index> = if (hasSingleIndex()) listOf(Index(start, stop)) else indexList ?: emptyList()
}

/** NewMultiLineValue (generic upstream) returns a MultiLineValue from the given string, bound to the given Decoder. */
@GoName("MultiLineValueOfString")
fun multiLineValueOf(v: String, decoder: Decoder?): MultiLineValue = newMultiLineValueFromString(v, decoder)

/** NewMultiLineValue (generic upstream) returns a MultiLineValue from the given bytes, bound to the given Decoder. */
@GoName("MultiLineValueOfBytes")
fun multiLineValueOf(v: ByteArray, decoder: Decoder?): MultiLineValue = newMultiLineValueFromString(bytesToReadOnlyString(v), decoder)

/** NewMultiLineValue (generic upstream) returns a MultiLineValue from the given Index, bound to the given Decoder. */
@GoName("MultiLineValueOfIndex")
fun multiLineValueOf(v: Index, decoder: Decoder?): MultiLineValue = newMultiLineValueFromIndex(v, decoder)

/** NewMultiLineValue (generic upstream) returns a MultiLineValue from the given list of Index, bound to the given Decoder. */
@GoName("MultiLineValueOfIndices")
fun multiLineValueOf(v: List<Index>, decoder: Decoder?): MultiLineValue = newMultiLineValueFromIndices(v, decoder)

/** NewMultiLineValueFromIndex returns a MultiLineValue backed by a single source position, bound to the given Decoder. */
fun newMultiLineValueFromIndex(i: Index, decoder: Decoder?): MultiLineValue = MultiLineValue(decoder, "", i.start, i.stop, null)

/** NewMultiLineValueFromIndices returns a MultiLineValue backed by source positions, bound to the given Decoder. */
fun newMultiLineValueFromIndices(indices: List<Index>, decoder: Decoder?): MultiLineValue {
    if (indices.size == 1) return MultiLineValue(decoder, "", indices[0].start, indices[0].stop, null)
    return MultiLineValue(decoder, "", 0, 0, indices)
}

/** NewMultiLineValueFromString returns a MultiLineValue backed by an owned string, bound to the given Decoder. */
fun newMultiLineValueFromString(s: String, decoder: Decoder?): MultiLineValue = MultiLineValue(decoder, s, 0, 0, null)

/** ValueBuilder is a helper for building a [Value]. */
class ValueBuilder {
    private var decoder: Decoder? = null
    private var s = ""
    private var start = 0
    private var stop = 0
    private var indices: ArrayList<Index>? = null

    /** AddIndex adds an Index to the builder. */
    fun addIndex(i: Index): ValueBuilder {
        if (start == 0 && stop == 0 && indices == null) {
            start = i.start
            stop = i.stop
            return this
        }
        return addToList(i)
    }

    private fun addToList(i: Index): ValueBuilder {
        var list = indices
        if (list == null) {
            list = ArrayList(8)
            list.add(Index(start, stop))
            start = 0
            stop = 0
            indices = list
        }
        list.add(i)
        return this
    }

    /**
     * Decoder sets the Decoder to be bound to the Value produced by build, buildSingleLine, or buildMultiLine.
     * If not set, the produced Value is bound to [IdentityDecoder].
     */
    fun decoder(d: Decoder?): ValueBuilder {
        decoder = d
        return this
    }

    private fun decoderOrDefault(): Decoder = decoder ?: IdentityDecoder

    /** AddSegment adds an Index derived from the given Segment to the builder. */
    fun addSegment(seg: Segment): ValueBuilder = addIndex(Index(seg.start, seg.stop))

    /** OwnedString sets an owned string value. When build is called, the resulting Value will be backed by this string rather than any accumulated indices. */
    fun ownedString(s: String): ValueBuilder {
        this.s = s
        return this
    }

    /** OwnedBytes sets an owned string value from the given byte slice. When build is called, the resulting Value will be backed by this string rather than any accumulated indices. */
    fun ownedBytes(bts: ByteArray): ValueBuilder {
        this.s = bytesToReadOnlyString(bts)
        return this
    }

    private fun isSingle(): Boolean = indices == null && s == ""

    /**
     * BuildMultiLine returns a MultiLineValue from the accumulated state.
     * If ownedString or ownedBytes was called, the result is backed by that string.
     * Otherwise, the result is backed by the accumulated indices.
     */
    fun buildMultiLine(): MultiLineValue {
        val d = decoderOrDefault()
        if (s != "") return newMultiLineValueFromString(s, d)
        if (isSingle()) return MultiLineValue(d, "", start, stop, null)
        return newMultiLineValueFromIndices(indices ?: emptyList(), d)
    }

    /**
     * BuildSingleLine returns a SingleLineValue from the accumulated state.
     * If ownedString or ownedBytes was called, the result is backed by that string.
     * Otherwise, the result is backed by the first accumulated index.
     */
    fun buildSingleLine(): SingleLineValue {
        val d = decoderOrDefault()
        if (s != "") return newSingleLineValueFromString(s, d)
        return SingleLineValue(d, "", start, stop)
    }

    /**
     * Build returns a Value from the accumulated state.
     * If ownedString or ownedBytes was called, the result is backed by that string.
     * Otherwise, the result is backed by the accumulated indices.
     */
    fun build(): Value {
        if (s != "") {
            if (s.indexOf('\n') == -1) return buildSingleLine()
            return buildMultiLine()
        }
        if (isSingle()) return buildSingleLine()
        return buildMultiLine()
    }
}

/**
 * A Lines value holds the raw content of a block node. It is either an owned string or a sequence of Segment values copied from the parser's source-segment list.
 *
 * Lines is used for block nodes whose rendered content is taken directly from the source (e.g. CodeBlock, FencedCodeBlock, HTMLBlock).
 *
 * Lines is always 'raw'; it does not perform any decoding of the source content.
 *
 * `Lines()` is Go's zero value: owned and empty. The segments are kept in a [SegmentList]; [segments] is a copy of them.
 */
class Lines(private var s: String = "", segs: ArrayList<Segment>? = null) {
    private var list: SegmentList? = if (segs == null) null else segmentListOf(segs)

    /** Segments returns the segments, allowing callers to read and otherwise inspect the segment list (null for an owned string). */
    fun segments(): List<Segment>? = list?.toList()

    /** The segments, null for an owned string: [segments] without the copy. */
    internal fun segmentList(): SegmentList? = list

    /** AppendSegment appends a Segment to the internal segment list. */
    fun appendSegment(seg: Segment) {
        val l = list ?: SegmentList().also { list = it }
        l.add(seg)
    }

    /** Truncate discards all segments after the first n segments. */
    fun truncate(n: Int) {
        list!!.truncate(n)
    }

    /** Bytes returns the concatenated byte content of all segments, or the owned string. The returned byte slice is read-only and should not be modified. */
    fun bytes(source: ByteArray): ByteArray {
        val segs = list ?: return stringToReadOnlyBytes(s)
        val n = segs.size
        if (n == 0) return ByteArray(0)
        if (n == 1) return segs.bytes(0, source)
        // If all segments are contiguous in the source with no padding or ForceNewline, return a single sub-slice to avoid allocation.
        var contiguous = true
        for (k in 0 until n) {
            if (segs.padding(k) != 0 || segs.forceNewline(k) || k > 0 && segs.start(k) != segs.stop(k - 1)) {
                contiguous = false
                break
            }
        }
        if (contiguous) return source.view(segs.start(0), segs.stop(n - 1))
        var sizeAdvice = 0
        for (k in 0 until n) {
            sizeAdvice += segs.stop(k) - segs.start(k) + segs.padding(k)
        }
        val result = ByteBuilder(sizeAdvice)
        for (k in 0 until n) {
            result.append(segs.bytes(k, source))
        }
        return result.bytes()
    }

    /** Str returns the string representation of this value. The returned string is read-only and should not be modified. See [bytes] for details on how the string is constructed from source segments. */
    fun str(source: ByteArray): String = if (isOwned()) s else bytesToReadOnlyString(bytes(source))

    /** WriteTo writes the value to the given buffer, using the [bytes]; it returns the number of bytes written. */
    fun writeTo(w: Writer, source: ByteArray): Int {
        val segs = list ?: return w.write(stringToReadOnlyBytes(s))
        if (segs.size == 0) return 0
        if (segs.size == 1) return w.write(segs.bytes(0, source))
        var n = 0
        for (k in 0 until segs.size) {
            val b = segs.bytes(k, source)
            n += w.write(b)
            if (segs.forceNewline(k) && (b.size == 0 || b[b.size - 1] != '\n'.b)) {
                n += w.write(NEWLINE)
            }
        }
        return n
    }

    /** IsOwned returns true if this value is an owned string not derived from the source byte slice. */
    fun isOwned(): Boolean = list == null
}

private val NEWLINE = byteArrayOf('\n'.b)

/** NewLines (generic upstream) returns a Lines from the given string. */
@GoName("LinesOfString")
fun linesOf(v: String): Lines = newLinesFromString(v)

/** NewLines (generic upstream) returns a Lines from the given bytes. */
@GoName("LinesOfBytes")
fun linesOf(v: ByteArray): Lines = newLinesFromString(bytesToReadOnlyString(v))

/** NewLines (generic upstream) returns a Lines from the given list of Segment. */
@GoName("LinesOfSegments")
fun linesOf(v: List<Segment>): Lines = newLinesFromSegments(v)

/** NewLinesFromSegments returns a Lines backed by source segments. */
fun newLinesFromSegments(segs: List<Segment>): Lines = Lines("", ArrayList(segs))

/** NewLinesFromString returns a Lines backed by an owned string. */
fun newLinesFromString(s: String): Lines = Lines(s, null)

/** A Segment struct holds information about source positions (a Go struct value). */
value class Segment(
    /** Start is a start position of the segment. */
    val start: Int,
    /** Stop is a stop position of the segment. This value should be excluded. */
    val stop: Int,
    /** Padding is a padding length of the segment. */
    val padding: Int = 0,
    /**
     * ForceNewline is true if the segment should be ended with a newline.
     * Some elements(i.e. CodeBlock, FencedCodeBlock) does not trim trailing newlines.
     * Spec defines that EOF is treated as a newline, so we need to add a newline to the end of the segment if it is not empty.
     *
     * i.e.:
     *
     *     ```go
     *     const test = "test"
     *
     * This code does not close the code block and ends with EOF. In this case, we need to add a newline to the end of the last line like `const test = "test"\n`.
     */
    val forceNewline: Boolean = false,
) {
    /** Bytes returns bytes of the segment. */
    fun bytes(source: ByteArray): ByteArray = segmentBytes(source, start, stop, padding, forceNewline)

    /** Str returns a string of the segment. */
    fun str(source: ByteArray): String = bytesToReadOnlyString(bytes(source))

    /** Len returns a length of the segment. */
    fun len(): Int = stop - start + padding

    /** Between returns a segment between this segment and the given segment. */
    fun between(other: Segment): Segment {
        if (stop != other.stop) throw IllegalStateException("invalid state")
        return Segment(start, other.start, padding - other.padding)
    }

    /** IsEmpty returns true if this segment is empty, otherwise false. */
    fun isEmpty(): Boolean = start >= stop && padding == 0

    /** IsBlank returns true if the given string is all space characters. */
    fun isBlank(source: ByteArray): Boolean {
        for (i in start until stop) {
            if (!isSpace(source[i])) return false
        }
        return true
    }

    /** TrimRightSpace returns a new segment by slicing off all trailing space characters. */
    fun trimRightSpace(source: ByteArray): Segment {
        val v = source.view(start, stop)
        val l = trimRightSpaceLength(v)
        if (l == v.size) return Segment(start, start)
        return Segment(start, stop - l, padding)
    }

    /** TrimLeftSpace returns a new segment by slicing off all leading space characters including padding. */
    fun trimLeftSpace(source: ByteArray): Segment {
        val v = source.view(start, stop)
        val l = trimLeftSpaceLength(v)
        return Segment(start + l, stop)
    }

    /**
     * TrimLeftSpaceWidth returns a new segment by slicing off leading space characters until the given width.
     *
     * Deprecated upstream: This method does not handle tabs correctly.
     */
    fun trimLeftSpaceWidth(width: Int, source: ByteArray): Segment {
        var w = width
        var pad = padding
        while (w > 0) {
            if (pad == 0) break
            pad--
            w--
        }
        if (w == 0) return Segment(start, stop, pad)
        var st = start
        for (k in start until stop) {
            if (st >= stop - 1 || w <= 0) break
            val c = source[k]
            if (c == ' '.b) {
                w--
            } else if (c == '\t'.b) {
                w -= 4
            } else {
                break
            }
            st++
        }
        if (w < 0) {
            pad = w * -1
        }
        return Segment(st, stop, pad)
    }

    /**
     * WithStart returns a new Segment with the given Start and the same Stop.
     * Padding and ForceNewline are reset to their zero values, since Padding describes space that precedes the original Start position.
     */
    fun withStart(v: Int): Segment = Segment(v, stop, 0)

    /** WithStop returns a new Segment with the given Stop and the same Start and Padding. ForceNewline is reset to false. */
    fun withStop(v: Int): Segment = Segment(start, v, padding)

    /** WithPadding returns a new Segment with the given Padding and the same Start, Stop and ForceNewline (a Go program writes `seg.Padding = v` on its copy). */
    fun withPadding(v: Int): Segment = Segment(start, stop, v, forceNewline)

    /** WithForceNewline returns a new Segment with the given ForceNewline and the same Start, Stop and Padding. */
    fun withForceNewline(v: Boolean): Segment = Segment(start, stop, padding, v)
}

/** The bytes of the segment `source[start until stop]` with padding spaces in front and, with forceNewline, a newline at the end. */
internal fun segmentBytes(source: ByteArray, start: Int, stop: Int, padding: Int, forceNewline: Boolean): ByteArray {
    if (padding == 0) {
        val result = source.view(start, stop)
        if (forceNewline && result.size > 0 && result[result.size - 1] != '\n'.b) {
            val slice = ByteArray(result.size + 1)
            result.copyInto(slice)
            slice[result.size] = '\n'.b
            return slice
        }
        return result
    }
    // Fill the padding directly instead of allocating a throwaway slice and copying it in.
    val result = ByteBuilder(padding + stop - start + 1)
    for (k in 0 until padding) {
        result.append(' '.b)
    }
    result.append(source, start, stop)
    val bytes = result.bytes()
    if (forceNewline && bytes.size > 0 && bytes[bytes.size - 1] != '\n'.b) {
        result.append('\n'.b)
        return result.bytes()
    }
    return bytes
}

/**
 * Upstream's `[]Segment` of a block or a [Lines] value. The first segment is a field, so a list of one segment is one object
 * (upstream's `single` field of a BaseBlock); the others are in [rest]. A block reader reads the list of its block without a copy,
 * as Go shares the slice.
 */
internal class SegmentList {
    var size = 0
        private set
    private var first = Segment(0, 0)
    private var rest: Array<Segment> = NO_SEGMENT_ARRAY

    private fun at(i: Int): Segment = if (i == 0) first else rest[i - 1]

    fun start(i: Int): Int = at(i).start

    fun stop(i: Int): Int = at(i).stop

    fun padding(i: Int): Int = at(i).padding

    fun forceNewline(i: Int): Boolean = at(i).forceNewline

    /** `segs[i]`. */
    operator fun get(i: Int): Segment {
        checkIndex(i)
        return at(i)
    }

    /** `segs = append(segs, seg)`. */
    fun add(seg: Segment) {
        if (size == 0) {
            size = 1
            first = seg
            return
        }
        if (size > rest.size) {
            // room for 8 segments at first, as upstream's `make([]Segment, 0, 8)` of a block's source, then twice the size
            val bigger = Array(maxOf(size * 2, 7)) { Segment(0, 0) }
            rest.copyInto(bigger)
            rest = bigger
        }
        rest[size - 1] = seg
        size++
    }

    /** `segs[i] = seg`. */
    operator fun set(i: Int, seg: Segment) {
        checkIndex(i)
        if (i == 0) first = seg else rest[i - 1] = seg
    }

    /** `segs[i] = segs[i].TrimRightSpace(source)`. */
    fun trimRightSpace(i: Int, source: ByteArray) {
        set(i, at(i).trimRightSpace(source))
    }

    /** `segs[i].Bytes(source)`. */
    fun bytes(i: Int, source: ByteArray): ByteArray = at(i).bytes(source)

    /** `segs[i].IsBlank(source)`. */
    fun isBlank(i: Int, source: ByteArray): Boolean = at(i).isBlank(source)

    /** `segs = segs[:n]` (n at most [size]). */
    fun truncate(n: Int) {
        if (n < size) size = maxOf(n, 0)
    }

    fun toList(): List<Segment> {
        val result = ArrayList<Segment>(size)
        for (i in 0 until size) {
            result.add(at(i))
        }
        return result
    }

    private fun checkIndex(i: Int) {
        if (i < 0 || i >= size) throw IndexOutOfBoundsException("index $i out of range [0, $size)")
    }
}

private val NO_SEGMENT_ARRAY = arrayOf<Segment>()

/** A [SegmentList] of [segs]. */
internal fun segmentListOf(segs: List<Segment>): SegmentList {
    val l = SegmentList()
    for (seg in segs) {
        l.add(seg)
    }
    return l
}
