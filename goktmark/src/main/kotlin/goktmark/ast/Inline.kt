package goktmark.ast

import go.io.Writer
import goktmark.text.MultiLineValue
import goktmark.text.SingleLineValue
import goktmark.text.Value
import goktmark.util.isBlank
import goktmark.util.stringToReadOnlyBytes
import goktmark.util.toRune

/** A BaseInline struct implements the Node interface partially: an inline node with children. */
abstract class BaseInline : BaseNode(), InlineNode {
    /** FirstRune implements [InlineNode].firstRune. */
    override fun firstRune(source: ByteArray): Pair<Char, Boolean> {
        val budget = ChildRuneBudget(MAX_CHILD_RUNE_SCAN)
        return childRune(this, source, true, budget)
    }

    /** LastRune implements [InlineNode].lastRune. */
    override fun lastRune(source: ByteArray): Pair<Char, Boolean> {
        val budget = ChildRuneBudget(MAX_CHILD_RUNE_SCAN)
        return childRune(this, source, false, budget)
    }
}

/** The first four bytes that are written to it; a fifth byte is an error (upstream's fourByteWriter). */
private class FourByteWriter : Writer {
    val buf = ByteArray(4)
    var written = 0

    override fun write(p: ByteArray): Int {
        var n = 0
        for (b in p) {
            if (written >= 4) throw IllegalStateException("buffer overflow")
            buf[written] = b
            written++
            n++
        }
        return n
    }
}

/** MAX_CHILD_RUNE_SCAN bounds the number of descendants visited by BaseInline. */
private const val MAX_CHILD_RUNE_SCAN = 64

private class ChildRuneBudget(var left: Int)

private fun childRune(node: Node, source: ByteArray, first: Boolean, budget: ChildRuneBudget): Pair<Char, Boolean> {
    var child = if (first) node.firstChild else node.lastChild
    while (child != null && budget.left > 0) {
        budget.left--
        val (r, ok) = if (child is InlineNode) {
            if (first) child.firstRune(source) else child.lastRune(source)
        } else {
            childRune(child, source, first, budget)
        }
        if (ok) return r to true
        child = if (first) child.nextSibling else child.previousSibling
    }
    return '\u0000' to false
}

/** The first rune of the decoded text of [value], upstream: `value.WriteTo(&fourByteWriter, source)` then ToRune. */
fun firstRuneOf(value: Value, source: ByteArray): Pair<Char, Boolean> {
    val fbw = FourByteWriter()
    try {
        value.writeTo(fbw, source)
    } catch (e: IllegalStateException) {
        // the buffer is full: four bytes hold any rune
    }
    if (fbw.written == 0) return '\u0000' to false
    return toRune(fbw.buf, 0) to true
}

/** The last rune of the decoded text of [value] (Text.LastRune). */
fun lastRuneOf(value: Value, source: ByteArray): Pair<Char, Boolean> {
    val v = value.value(source)
    if (v.length == 0) return '\u0000' to false
    return toRune(stringToReadOnlyBytes(v), v.length - 1) to true
}

/** A Text struct represents a textual content of the Markdown text. */
class Text(
    /** Value is the text value. It is either a source position or an owned string. */
    var value: SingleLineValue,
) : NodeBase(), InlineNode {
    private var flags = 0

    /** Pos implements Node.Pos. */
    override fun pos(): Int = if (value.isOwned()) -1 else value.start

    /** SetPos implements Node.SetPos. */
    override fun setPos(v: Int) {}

    /** FirstRune implements [InlineNode].firstRune. */
    override fun firstRune(source: ByteArray): Pair<Char, Boolean> = firstRuneOf(value, source)

    /** LastRune implements [InlineNode].lastRune. */
    override fun lastRune(source: ByteArray): Pair<Char, Boolean> = lastRuneOf(value, source)

    /** SoftLineBreak returns true if this node ends with a new line, otherwise false. */
    fun softLineBreak(): Boolean = flags and TEXT_SOFT_LINE_BREAK != 0

    /** SetSoftLineBreak sets whether this node ends with a new line. */
    fun setSoftLineBreak(v: Boolean) {
        if (v) {
            flags = flags or TEXT_SOFT_LINE_BREAK
        } else {
            flags = flags and TEXT_SOFT_LINE_BREAK.inv()
        }
    }

    /**
     * HardLineBreak returns true if this node ends with a hard line break.
     * See https://spec.commonmark.org/0.30/#hard-line-breaks for details.
     */
    fun hardLineBreak(): Boolean = flags and TEXT_HARD_LINE_BREAK != 0

    /** SetHardLineBreak sets whether this node ends with a hard line break. */
    fun setHardLineBreak(v: Boolean) {
        if (v) {
            flags = flags or TEXT_HARD_LINE_BREAK
        } else {
            flags = flags and TEXT_HARD_LINE_BREAK.inv()
        }
    }

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump {
        val m = HashMap<String, Any?>()
        m["Value"] = value
        val fs = textFlagsString(flags)
        if (fs.length != 0) {
            m["Flags"] = fs
        }
        return NodeDump(this, m)
    }

    override val kind: NodeKind get() = KindText
}

private const val TEXT_SOFT_LINE_BREAK = 1
private const val TEXT_HARD_LINE_BREAK = 2

private fun textFlagsString(flags: Int): String {
    val buf = ArrayList<String>()
    if (flags and TEXT_SOFT_LINE_BREAK != 0) {
        buf.add("SoftLineBreak")
    }
    if (flags and TEXT_HARD_LINE_BREAK != 0) {
        buf.add("HardLineBreak")
    }
    return buf.joinToString(", ")
}

/** KindText is a NodeKind of the Text node. */
val KindText = newNodeKind("Text")

/** A CodeSpan struct represents a code span of Markdown text. */
class CodeSpan(
    /**
     * Value holds the content of this code span.
     * The content is sourced from the raw Markdown text and may span multiple source lines.
     *
     * This value is expected to be a single line; CommonMark requires that code span content is normalized to a single line by replacing newlines with spaces.
     *
     * The normalized content is returned by the value and writeTo methods of [Value].
     * The bytes and str methods return the raw source.
     */
    var value: Value,
) : NodeBase(), InlineNode {
    /** IsBlank returns true if this node consists of spaces, otherwise false. */
    fun isBlank(source: ByteArray): Boolean = isBlank(value.bytes(source))

    /** Pos implements Node.Pos. */
    override fun pos(): Int = if (value.isOwned()) -1 else value.index().start

    /** SetPos implements Node.SetPos. */
    override fun setPos(v: Int) {}

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, mapOf("Value" to value))

    /** FirstRune implements [InlineNode].firstRune. */
    override fun firstRune(source: ByteArray): Pair<Char, Boolean> = firstRuneOf(value, source)

    /** LastRune implements [InlineNode].lastRune. */
    override fun lastRune(source: ByteArray): Pair<Char, Boolean> = lastRuneOf(value, source)

    override val kind: NodeKind get() = KindCodeSpan
}

/** KindCodeSpan is a NodeKind of the CodeSpan node. */
val KindCodeSpan = newNodeKind("CodeSpan")

/** An Emphasis struct represents an emphasis of Markdown text (e.g. *text* or _text_). */
class Emphasis : BaseInline() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindEmphasis
}

/** KindEmphasis is a NodeKind of the Emphasis node. */
val KindEmphasis = newNodeKind("Emphasis")

/** A Strong struct represents strong importance of Markdown text (e.g. **text** or __text__). */
class Strong : BaseInline() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindStrong
}

/** KindStrong is a NodeKind of the Strong node. */
val KindStrong = newNodeKind("Strong")

/** ReferenceLinkKind represents the kind of a reference link. */
value class ReferenceLinkKind(val id: Int) {
    /** String returns a string representation of this reference link kind. */
    override fun toString(): String = when (id) {
        1 -> "Full"
        2 -> "Collapsed"
        3 -> "Shortcut"
        else -> "Unknown($id)"
    }
}

/** ReferenceLinkKindFull indicates that a reference link has a full reference like [foo][bar]. */
val ReferenceLinkKindFull = ReferenceLinkKind(1)

/** ReferenceLinkKindCollapsed indicates that a reference link has a collapsed reference like [foo][]. */
val ReferenceLinkKindCollapsed = ReferenceLinkKind(2)

/** ReferenceLinkKindShortcut indicates that a reference link has a shortcut reference like [foo]. */
val ReferenceLinkKindShortcut = ReferenceLinkKind(3)

/** ReferenceLink struct represents a reference link of the Markdown text. */
class ReferenceLink(
    /** ReferenceLinkKind is the kind of this reference link. */
    val referenceLinkKind: ReferenceLinkKind,
    /** Value is a value of this reference link. */
    val value: MultiLineValue,
)

private fun dumpLinkOrImage(
    node: Node,
    destination: SingleLineValue,
    title: MultiLineValue,
    reference: ReferenceLink?,
): NodeDump {
    val m = HashMap<String, Any?>()
    m["Destination"] = destination
    if (!title.isEmpty()) {
        m["Title"] = title
    }
    if (reference != null) {
        m["Reference"] = DumpMap(mapOf("Kind" to reference.referenceLinkKind.toString(), "Value" to reference.value))
    }
    return NodeDump(node, m)
}

/**
 * A Link struct represents a link of the Markdown text.
 *
 * `Link(destination, title, reference)` is upstream's `NewLink(destination, WithLinkTitle(title), WithLinkReference(kind, value))`.
 */
class Link(
    /** Destination is a destination(URL) of this link. */
    var destination: SingleLineValue,
    /** Title is a title of this link. */
    var title: MultiLineValue = MultiLineValue(),
    /** Reference is a reference of this link. This field is used for reference links. If this link is not a reference link, this field is null. */
    var reference: ReferenceLink? = null,
) : BaseInline() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = dumpLinkOrImage(this, destination, title, reference)

    override val kind: NodeKind get() = KindLink
}

/** KindLink is a NodeKind of the Link node. */
val KindLink = newNodeKind("Link")

/**
 * An Image struct represents an image of the Markdown text.
 *
 * `Image(destination, title, reference)` is upstream's `NewImage(destination, WithLinkTitle(title), WithLinkReference(kind, value))`.
 */
class Image(
    /** Destination is a destination(URL) of this link. */
    var destination: SingleLineValue,
    /** Title is a title of this link. */
    var title: MultiLineValue = MultiLineValue(),
    /** Reference is a reference of this link. This field is used for reference links. If this link is not a reference link, this field is null. */
    var reference: ReferenceLink? = null,
) : BaseInline() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = dumpLinkOrImage(this, destination, title, reference)

    override val kind: NodeKind get() = KindImage
}

/** KindImage is a NodeKind of the Image node. */
val KindImage = newNodeKind("Image")

/**
 * An AutoLink struct represents an autolink of the Markdown text.
 *
 * `AutoLink(destination, label, text)` is upstream's `NewAutoLink(destination, label, WithAutoLinkText(text))`.
 */
class AutoLink(
    /** Destination is the URL used for the href attribute. For email autolinks, it includes the "mailto:" prefix. */
    var destination: SingleLineValue,
    /** Label is the display text shown inside the link element. */
    var label: SingleLineValue,
    /** Text is the original text as parsed from source, including any surrounding syntax characters (e.g. "<" and ">" for CommonMark autolinks). */
    var text: SingleLineValue = SingleLineValue(),
) : BaseInline() {
    /** FirstRune implements [InlineNode].firstRune. */
    override fun firstRune(source: ByteArray): Pair<Char, Boolean> {
        val v = label.value(source)
        if (v.length == 0) return '\u0000' to false
        return toRune(stringToReadOnlyBytes(v), 0) to true
    }

    /** LastRune implements [InlineNode].lastRune. */
    override fun lastRune(source: ByteArray): Pair<Char, Boolean> = lastRuneOf(label, source)

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(
        this,
        mapOf("Destination" to destination, "Label" to label, "Text" to text),
    )

    override val kind: NodeKind get() = KindAutoLink
}

/** KindAutoLink is a NodeKind of the AutoLink node. */
val KindAutoLink = newNodeKind("AutoLink")

/** A RawHTML struct represents an inline raw HTML of the Markdown text. */
class RawHTML(
    /** Value holds the raw HTML content. */
    var value: MultiLineValue,
) : NodeBase(), InlineNode {
    /** Pos implements Node.Pos. */
    override fun pos(): Int = if (value.isOwned()) -1 else value.index().start

    /** SetPos implements Node.SetPos. */
    override fun setPos(v: Int) {}

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, mapOf("Value" to value))

    /** FirstRune implements [InlineNode].firstRune. */
    override fun firstRune(source: ByteArray): Pair<Char, Boolean> = '<' to true

    /** LastRune implements [InlineNode].lastRune. */
    override fun lastRune(source: ByteArray): Pair<Char, Boolean> = '>' to true

    override val kind: NodeKind get() = KindRawHTML
}

/** KindRawHTML is a NodeKind of the RawHTML node. */
val KindRawHTML = newNodeKind("RawHTML")
