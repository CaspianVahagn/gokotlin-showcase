package goktmark.parser

import goktmark.ast.BaseNode
import goktmark.ast.InlineNode
import goktmark.ast.Node
import goktmark.ast.NodeBase
import goktmark.ast.NodeDump
import goktmark.ast.NodeKind
import goktmark.ast.Text
import goktmark.ast.firstRuneOf
import goktmark.ast.lastRuneOf
import goktmark.ast.newNodeKind
import goktmark.text.Reader
import goktmark.text.SingleLineValue
import goktmark.util.b
import goktmark.util.indexByte
import goktmark.util.isPunctRune
import goktmark.util.isSpaceRune
import goktmark.util.toRune
import goktmark.util.u

/** fastPathMax is the maximum length of a delimiter run that can be processed by the fast path. */
private const val FAST_PATH_MAX = 256

/** A DelimiterProcessor interface provides a set of functions about Delimiter nodes. */
interface DelimiterProcessor {
    /** IsDelimiter returns true if given character is a delimiter, otherwise false. */
    fun isDelimiter(b: Byte): Boolean

    /** CanOpenCloser returns true if given opener can be matched with given closer to open a span that the closer ends, otherwise false. */
    fun canOpenCloser(opener: Delimiter, closer: Delimiter): Boolean

    /** OnMatch will be called when new matched delimiter found. OnMatch should return a new Node correspond to the matched delimiter. */
    fun onMatch(consumes: Int): Node?
}

/**
 * A Delimiter struct represents a delimiter like '*' of the Markdown text.
 *
 * Upstream embeds an ast.Text and puts that embedded node into the tree when the delimiter turns into text; here the delimiter
 * has the [value] of that Text and [toText] makes the Text node. (Delimiter cannot extend Text: `n is Text` must be false for a
 * delimiter, as `n.(*ast.Text)` is in Go.)
 */
class Delimiter(
    /** CanOpen is set true if this delimiter can open a span for a new node. See https://spec.commonmark.org/0.30/#can-open-emphasis for details. */
    var canOpen: Boolean,
    /** CanClose is set true if this delimiter can close a span for a new node. */
    var canClose: Boolean,
    /** Length is a remaining length of this delimiter. */
    var length: Int,
    /** Char is a character of this delimiter. */
    val char: Byte,
    /** Processor is a DelimiterProcessor associated with this delimiter. */
    val processor: DelimiterProcessor,
) : NodeBase(), InlineNode {
    /** OriginalLength is a original length of this delimiter. */
    var originalLength: Int = length

    /** PreviousDelimiter is a previous sibling delimiter node of this delimiter. */
    var previousDelimiter: Delimiter? = null

    /** NextDelimiter is a next sibling delimiter node of this delimiter. */
    var nextDelimiter: Delimiter? = null

    /** The Value of the embedded Text. */
    var value: SingleLineValue = SingleLineValue()

    override fun pos(): Int = if (value.isOwned()) -1 else value.start

    override fun setPos(v: Int) {}

    override fun firstRune(source: ByteArray): Pair<Char, Boolean> = firstRuneOf(value, source)

    override fun lastRune(source: ByteArray): Pair<Char, Boolean> = lastRuneOf(value, source)

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(
        this,
        mapOf(
            "CanOpen" to canOpen,
            "CanClose" to canClose,
            "OriginalLength" to originalLength,
            "Char" to byteArrayOf(char).decodeToString(),
        ),
    )

    override val kind: NodeKind get() = kindDelimiter

    /** ConsumeCharacters consumes delimiters. */
    fun consumeCharacters(n: Int) {
        length -= n
        value = value.withStop(value.start + length)
    }

    /** CalcConsumption calculates how many characters should be used for opening a new span correspond to given closer. */
    fun calcConsumption(closer: Delimiter): Int {
        if ((canClose || closer.canOpen) && (originalLength + closer.originalLength) % 3 == 0 && closer.originalLength % 3 != 0) return 0
        if (length >= 2 && closer.length >= 2) return 2
        return 1
    }

    internal fun toText() {
        replaceWithText(this, Text(value))
    }
}

/**
 * Puts [t] where [n] is. Upstream's `ReplaceChildInPlace(n, &n.Text)` relinks the neighbours only, because the embedded Text
 * shares its parent and sibling fields with [n]; the separate Text here gets them copied first.
 */
internal fun replaceWithText(n: Node, t: Text) {
    val p = n.parent!!
    if (p is BaseNode) {
        t.parent = p
        t.previousSibling = n.previousSibling
        t.nextSibling = n.nextSibling
        p.replaceChildInPlace(n, t)
        return
    }
    val next = n.nextSibling
    p.removeChild(n)
    if (next != null) {
        p.insertBefore(next, t)
    } else {
        p.appendChild(t)
    }
}

private val kindDelimiter = newNodeKind("Delimiter")

/** NewDelimiter returns a new Delimiter node. */
fun newDelimiter(canOpen: Boolean, canClose: Boolean, length: Int, char: Byte, processor: DelimiterProcessor): Delimiter =
    Delimiter(canOpen, canClose, length, char, processor)

/**
 * IsLeftFlankingDelimiterRun returns true if the position represents a left-flanking delimiter run as defined by the CommonMark spec.
 * before is the character preceding the delimiter run and after is the character immediately following it.
 */
fun isLeftFlankingDelimiterRun(before: Char, after: Char): Boolean {
    val afterIsWhitespace = isSpaceRune(after)
    val afterIsPunctuation = isPunctRune(after)
    val beforeIsWhitespace = isSpaceRune(before)
    val beforeIsPunctuation = isPunctRune(before)
    return !afterIsWhitespace && (!afterIsPunctuation || beforeIsWhitespace || beforeIsPunctuation)
}

/**
 * IsRightFlankingDelimiterRun returns true if the position represents a right-flanking delimiter run as defined by the CommonMark spec.
 * before is the character preceding the delimiter run and after is the character immediately following it.
 */
fun isRightFlankingDelimiterRun(before: Char, after: Char): Boolean {
    val afterIsWhitespace = isSpaceRune(after)
    val afterIsPunctuation = isPunctRune(after)
    val beforeIsWhitespace = isSpaceRune(before)
    val beforeIsPunctuation = isPunctRune(before)
    return !beforeIsWhitespace && (!beforeIsPunctuation || afterIsWhitespace || afterIsPunctuation)
}

/** ParseDelimiterFunc scans a delimiter from block, and if found sets its segment, advances the reader, pushes it onto the delimiter list, and returns it. */
typealias ParseDelimiterFunc = (block: Reader, minimum: Int, processor: DelimiterProcessor, pc: Context) -> Node?

/** ParseDelimiter is a default implementation of [ParseDelimiterFunc] that follows the CommonMark spec. */
fun parseDelimiter(block: Reader, minimum: Int, processor: DelimiterProcessor, pc: Context): Node? {
    val before = block.precedingCharacter()
    val (line, segment) = block.peekLine()
    if (line == null || line.size == 0) return null
    val c = line[0]
    if (!processor.isDelimiter(c)) return null
    var j = 0
    while (j < line.size && line[j] == c) {
        j++
    }
    if (j < minimum) return null
    var after = ' '
    if (j < line.size) {
        after = toRune(line, j)
    }

    val (canOpen, canClose) = parseDelimiterOpenClose(before, after, c)
    if (!canOpen && !canClose) { // not a delimiter, just a text
        return ConsumeText(j)
    }

    // Fast path: simple emphasis
    if (line.size < FAST_PATH_MAX && canOpen && j >= minimum && (!canClose || !hasSameCharOpener(pc, c))) {
        val fast = parseSimpleDelimitedText(block, line, segment.start, c, j, canOpen, canClose, processor, pc)
        if (fast != null) return fast
    }

    val node = newDelimiter(canOpen, canClose, j, c, processor)
    node.value = SingleLineValue(block.decoder(), "", segment.start, segment.start + j)
    block.advance(j)
    pc.pushDelimiter(node)
    return node
}

private fun parseSimpleDelimitedText(
    block: Reader,
    line: ByteArray,
    segmentStart: Int,
    c: Byte,
    openerLen: Int,
    canOpen: Boolean,
    canClose: Boolean,
    processor: DelimiterProcessor,
    pc: Context,
): Node? {
    if (!canOpen) return null
    if (pc !is ParseContext) return null
    val parsers = pc.inlineParsers ?: return null

    // If any space triggered inline parser is registered, we cannot use the fast path
    // except for the case where there is only one space triggered inline parser and it is LinkifyParser.
    if (!pc.canUseDelimiterFastPath()) return null
    val hasLinkifyPrefixes = pc.linkifyScanner() != null

    // hop to the next occurrence of c and check whether it can close our opener.
    var scanStart = openerLen
    var absIdx: Int
    var closerLen: Int
    while (true) {
        absIdx = indexByte(line, scanStart, c)
        if (absIdx < 0) return null

        var k = absIdx
        while (k < line.size && line[k] == c) {
            k++
        }
        closerLen = k - absIdx

        // Opener-shorter-than-closer: fast path unsupported.
        if (closerLen > openerLen) return null

        // Cheap byte-level pre-filter. `absIdx >= openerLen >= 1`, so absIdx-1 is always a valid index.
        val prev = line[absIdx - 1]
        if (prev == ' '.b || prev == '\t'.b || prev == '\\'.b) {
            scanStart = k
            continue
        }

        // Strict rune-based flanking.
        val beforeRune = toRune(line, absIdx - 1)
        var afterRune = ' '
        if (k < line.size && line[k] != '\n'.b) {
            afterRune = toRune(line, k)
        }
        val (closerCanOpen, closerCanClose) = parseDelimiterOpenClose(beforeRune, afterRune, c)
        if (!closerCanClose) {
            scanStart = k
            continue
        }
        // CommonMark Rule 9
        if ((canClose || closerCanOpen) && (openerLen + closerLen) % 3 == 0 && closerLen % 3 != 0) return null
        break
    }

    val k = absIdx + closerLen

    // fast path supports only single-text node.
    var i = openerLen
    while (i < absIdx) {
        val ch = line[i]
        if (i == openerLen && charFlags[ch.u] and CHAR_FLAG_PUNCT == 0 && hasLinkifyPrefixes) {
            if (pc.hasLinkifyPrefixes(line.view(i))) return null
        }
        if (ch == '\\'.b && i + 1 < absIdx) {
            i += 2
            continue
        }
        if (ch == '\n'.b) return null
        if (charFlags[ch.u] and CHAR_FLAG_SPACE != 0 && hasLinkifyPrefixes && i + 1 < absIdx) {
            if (pc.hasLinkifyPrefixes(line.view(i + 1))) return null
            i++
            continue
        }
        if (parsers[ch.u] != null) return null
        i++
    }

    if (openerLen - closerLen > 0) return null

    var inner: Node = Text(SingleLineValue(block.decoder(), "", segmentStart + openerLen, segmentStart + absIdx))
    var remaining = closerLen
    while (remaining > 0) {
        var consume = 1
        if (remaining >= 2) {
            consume = 2
        }
        val container = processor.onMatch(consume) ?: return null
        container.appendChild(inner)
        container.setPos(segmentStart + (openerLen - closerLen))
        inner = container
        remaining -= consume
    }
    block.advance(k)
    return inner
}

/** (canOpen, canClose). */
private fun parseDelimiterOpenClose(before: Char, after: Char, c: Byte): Pair<Boolean, Boolean> {
    val beforeIsSpace = runeIsSpace(before)
    val beforeIsPunct = runeIsPunct(before)
    val afterIsSpace = runeIsSpace(after)
    val afterIsPunct = runeIsPunct(after)
    val isLeft = !afterIsSpace && (!afterIsPunct || beforeIsSpace || beforeIsPunct)
    val isRight = !beforeIsSpace && (!beforeIsPunct || afterIsSpace || afterIsPunct)
    if (c == '_'.b) return (isLeft && (!isRight || beforeIsPunct)) to (isRight && (!isLeft || afterIsPunct))
    return isLeft to isRight
}

/**
 * ParseDelimiterSimple is a simpler implementation of [ParseDelimiterFunc].
 *
 * This function determines flankings based on original Markdown like simple rules:
 *
 *   - If the character after the delimiter is a space, the delimiter cannot open a span.
 *   - If the character before the delimiter is a space, the delimiter cannot close a span.
 *
 * These rules are easy to understand even for non-engineer writers.
 * While CommonMark rules do not work well with CJK, these rules often work well with CJK.
 */
fun parseDelimiterSimple(block: Reader, minimum: Int, processor: DelimiterProcessor, pc: Context): Node? {
    val before = block.precedingCharacter()
    val (line, segment) = block.peekLine()
    if (line == null || line.size == 0) return null
    val c = line[0]
    if (!processor.isDelimiter(c)) return null
    var j = 0
    while (j < line.size && line[j] == c) {
        j++
    }
    if (j < minimum) return null
    var after = ' '
    if (j < line.size) {
        after = toRune(line, j)
    }

    val last = pc.lastDelimiter()
    var beforeIsDelimiter = false
    if (last != null && last.value.stop == segment.start) {
        beforeIsDelimiter = true
        last.canClose = true
    }
    val isLeft = !isSpaceRune(after)
    val isRight = !isSpaceRune(before) || beforeIsDelimiter
    val canOpen: Boolean
    val canClose: Boolean
    if (c == '_'.b) {
        canOpen = isLeft && (!isRight || beforeIsDelimiter)
        canClose = isRight && !isLeft
    } else {
        canOpen = isLeft
        canClose = isRight
    }

    val node = newDelimiter(canOpen, canClose, j, c, processor)
    node.value = SingleLineValue(block.decoder(), "", segment.start, segment.start + j)
    block.advance(j)
    pc.pushDelimiter(node)
    return node
}

private fun hasSameCharOpener(pc: Context, c: Byte): Boolean {
    var d = pc.firstDelimiter()
    while (d != null) {
        if (d.char == c && d.canOpen) return true
        d = d.nextDelimiter
    }
    return false
}

/** The first result of upstream's runeClass. */
private fun runeIsSpace(r: Char): Boolean =
    if (r.code < 0x80) charFlags[r.code] and CHAR_FLAG_SPACE != 0 || r == '\n' || r == '\r' else isSpaceRune(r)

/** The second result of upstream's runeClass. */
private fun runeIsPunct(r: Char): Boolean = if (r.code < 0x80) charFlags[r.code] and CHAR_FLAG_PUNCT != 0 else isPunctRune(r)

private const val DELIMITER_CLASS_COUNT = 3

private fun delimiterClassIndex(canOpen: Boolean, originalLengthMod3: Int): Int =
    if (canOpen) originalLengthMod3 else DELIMITER_CLASS_COUNT + originalLengthMod3

/** The openers bottoms of '*', '_' and '~' (6 each, in one array) and of any other delimiter character. */
private class DelimiterOpenersBottoms {
    val known = IntArray(DELIMITER_CLASS_COUNT * 2 * 3)
    var other: HashMap<Int, IntArray>? = null

    private fun slot(char: Byte): Int = when (char) {
        '*'.b -> 0
        '_'.b -> 1
        '~'.b -> 2
        else -> -1
    }

    fun get(char: Byte, index: Int): Int {
        val s = slot(char)
        if (s >= 0) return known[s * DELIMITER_CLASS_COUNT * 2 + index]
        val values = other?.get(char.u) ?: return 0
        return values[index]
    }

    fun set(char: Byte, index: Int, lowerBound: Int) {
        val s = slot(char)
        if (s >= 0) {
            known[s * DELIMITER_CLASS_COUNT * 2 + index] = lowerBound
            return
        }
        var m = other
        if (m == null) {
            m = HashMap()
            other = m
        }
        var values = m[char.u]
        if (values == null) {
            values = IntArray(DELIMITER_CLASS_COUNT * 2)
            m[char.u] = values
        }
        values[index] = lowerBound
    }
}

/**
 * ProcessDelimiters processes the delimiter list in the context. Processing will be stop when reaching the bottom.
 *
 * If you implement an inline parser that can have other inline nodes as children, you should call this function when nesting span has closed.
 */
fun processDelimiters(bottom: Node?, pc: Context) {
    if (pc.lastDelimiter() == null) return

    var closer: Delimiter?
    if (bottom is Delimiter) {
        closer = bottom.nextDelimiter
    } else {
        closer = pc.firstDelimiter()
    }
    if (closer == null) {
        pc.clearDelimiters(bottom)
        return
    }

    val openersBottom = DelimiterOpenersBottoms()

    while (closer != null) {
        if (!closer.canClose) {
            closer = closer.nextDelimiter
            continue
        }
        val idx = delimiterClassIndex(closer.canOpen, closer.originalLength % 3)
        val lowerBound = openersBottom.get(closer.char, idx)

        var consume = 0
        var found = false
        var maybeOpener = false
        var opener = closer.previousDelimiter
        while (opener != null && opener !== bottom && (lowerBound == 0 || opener.value.start >= lowerBound - 1)) {
            if (opener.canOpen && opener.processor.canOpenCloser(opener, closer)) {
                maybeOpener = true
                consume = opener.calcConsumption(closer)
                if (consume > 0) {
                    found = true
                    break
                }
            }
            opener = opener.previousDelimiter
        }
        if (!found || opener == null) {
            val next = closer.nextDelimiter
            if (!maybeOpener && !closer.canOpen) {
                pc.removeDelimiter(closer)
            }
            openersBottom.set(closer.char, idx, closer.value.start + 1)
            closer = next
            continue
        }
        opener.consumeCharacters(consume)
        closer.consumeCharacters(consume)

        val node = opener.processor.onMatch(consume)!!
        node.setPos(opener.value.start)

        val parent = opener.parent!!
        var child = opener.nextSibling

        while (child != null && child !== closer) {
            val next = child.nextSibling
            node.appendChild(child)
            child = next
        }
        parent.insertAfter(opener, node)

        var c = opener.nextDelimiter
        while (c != null && c !== closer) {
            val next = c.nextDelimiter
            pc.removeDelimiter(c)
            c = next
        }

        if (opener.length == 0) {
            pc.removeDelimiter(opener)
        }

        if (closer.length == 0) {
            val next = closer.nextDelimiter
            pc.removeDelimiter(closer)
            closer = next
        }
    }
    pc.clearDelimiters(bottom)
}
