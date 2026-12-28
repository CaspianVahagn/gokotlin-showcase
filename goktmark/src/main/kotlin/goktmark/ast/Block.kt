package goktmark.ast

import gokotlin.GoName
import goktmark.text.Lines
import goktmark.text.MultiLineValue
import goktmark.text.Segment
import goktmark.text.SegmentList
import goktmark.text.segmentListOf
import goktmark.text.SingleLineValue
import goktmark.util.b
import goktmark.util.bytesToReadOnlyString
import goktmark.util.isSpace
import goktmark.util.stringToReadOnlyBytes

/** A BaseBlock struct implements the Node interface partially. */
abstract class BaseBlock : BaseNode(), BlockNode {
    private var blankPreviousLines = false

    // The segments (SegmentList, which holds a first segment without an array, as upstream's `single` field). [listed] is
    // upstream's `source != nil`: false while the node holds a single segment that came from appendSource (Paragraph.pos reads it).
    private var src: SegmentList? = null
    private var listed = false

    /** HasBlankPreviousLines implements Node.HasBlankPreviousLines. */
    override fun hasBlankPreviousLines(): Boolean = blankPreviousLines

    /** SetBlankPreviousLines implements Node.SetBlankPreviousLines. */
    override fun setBlankPreviousLines(v: Boolean) {
        blankPreviousLines = v
    }

    /** Source implements BlockNode.Source: a snapshot of the segments (the parser reads [sourceList]). */
    override fun source(): List<Segment> = src?.toList() ?: emptyList()

    override fun sourceLen(): Int = src?.size ?: 0

    override fun sourceAt(i: Int): Segment {
        val l = src ?: throw IndexOutOfBoundsException("index $i out of range")
        return l[i]
    }

    override fun setSourceAt(i: Int, seg: Segment) {
        val l = src ?: throw IndexOutOfBoundsException("index $i out of range")
        l[i] = seg
    }

    /** The segments (null if there are none): [source] without the copy. */
    internal fun sourceList(): SegmentList? = src

    /** True if there is no source segment (upstream reads its `source` field: a single segment is not in it). */
    internal fun hasNoSourceList(): Boolean = !listed || sourceLen() == 0

    /** `n.SetSource(n.Source())` without the two list copies: the same segments, held in the list (what [Paragraph.pos] reads). */
    internal fun keepSourceAsList() {
        if (sourceLen() != 0) listed = true
    }

    /** SetSource implements BlockNode.SetSource. An empty list is upstream's nil: the next AppendSource keeps a single segment again. */
    override fun setSource(v: List<Segment>) {
        src = if (v.isEmpty()) null else segmentListOf(v)
        listed = src != null
    }

    /** AppendSource implements BlockNode.AppendSource. */
    override fun appendSource(seg: Segment) {
        val l = src ?: SegmentList().also { src = it }
        // a second segment turns upstream's single segment into the list
        if (l.size != 0) listed = true
        l.add(seg)
    }
}

/** TerminalBlockNode is a block node without children and without source segments (upstream's unexported `terminalBlockNode`). */
abstract class TerminalBlockNode : NodeBase(), BlockNode {
    private var blankPreviousLines = false
    private var position = -1

    override fun pos(): Int = position

    override fun setPos(v: Int) {
        position = v
    }

    override fun hasBlankPreviousLines(): Boolean = blankPreviousLines

    override fun setBlankPreviousLines(v: Boolean) {
        blankPreviousLines = v
    }

    override fun source(): List<Segment> = emptyList()

    override fun setSource(v: List<Segment>) {}

    override fun appendSource(seg: Segment) {}

    override fun sourceLen(): Int = 0

    override fun sourceAt(i: Int): Segment = throw IndexOutOfBoundsException("index $i out of range")

    override fun setSourceAt(i: Int, seg: Segment) = throw IndexOutOfBoundsException("index $i out of range")
}

/** A Document struct is a root node of Markdown text. */
class Document : BaseBlock() {
    private var metadata: HashMap<String, Any?>? = null

    init {
        setBlankPreviousLines(true)
    }

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    /** Pos implements Node.Pos. */
    override fun pos(): Int = 0

    override val kind: NodeKind get() = KindDocument

    /** OwnerDocument implements Node.OwnerDocument. */
    override fun ownerDocument(): Document? = this

    /** Metadata returns metadata of this document. */
    fun metadata(): MutableMap<String, Any?> = metadata ?: HashMap<String, Any?>().also { metadata = it }

    /** SetMetadata sets given metadata to this document. */
    fun setMetadata(meta: Map<String, Any?>) {
        val m = metadata()
        for ((k, v) in meta) m[k] = v
    }

    /** AddMeta adds given metadata to this document. */
    fun addMeta(key: String, value: Any?) {
        metadata()[key] = value
    }
}

/** KindDocument is a NodeKind of the Document node. */
val KindDocument = newNodeKind("Document")

/** A Paragraph struct represents a paragraph of Markdown text. */
class Paragraph : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    /** Pos implements Node.Pos. */
    override fun pos(): Int = if (hasNoSourceList()) -1 else sourceList()!!.start(0)

    override val kind: NodeKind get() = KindParagraph
}

/** KindParagraph is a NodeKind of the Paragraph node. */
val KindParagraph = newNodeKind("Paragraph")

/** IsParagraph returns true if the given node is a Paragraph node, otherwise false. */
fun isParagraph(node: Node?): Boolean = node != null && node.kind == KindParagraph

/** HeadingKind represents the kind of a Heading: ATX or Setext. */
value class HeadingKind(val id: Int) {
    /** String returns a human-readable name of the HeadingKind. */
    override fun toString(): String = when (id) {
        1 -> "ATX"
        2 -> "Setext"
        else -> "Unknown"
    }
}

/** HeadingKindATX represents an ATX heading (e.g. ## heading). */
val HeadingKindATX = HeadingKind(1)

/** HeadingKindSetext represents a Setext heading (underline style). */
val HeadingKindSetext = HeadingKind(2)

/** A Heading struct represents headings like SetextHeading and ATXHeading. */
class Heading(
    /** Level is the level of this heading. This value is between 1 and 6. */
    var level: Int,
    /** HeadingKind indicates whether this is an ATX or Setext heading. */
    var headingKind: HeadingKind,
) : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(
        this,
        mapOf("Level" to level, "HeadingKind" to headingKind.toString()),
    )

    override val kind: NodeKind get() = KindHeading
}

/** KindHeading is a NodeKind of the Heading node. */
val KindHeading = newNodeKind("Heading")

/** A ThematicBreak struct represents a thematic break of Markdown text. */
class ThematicBreak : TerminalBlockNode() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindThematicBreak
}

/** KindThematicBreak is a NodeKind of the ThematicBreak node. */
val KindThematicBreak = newNodeKind("ThematicBreak")

/** CodeBlockKind represents the kind of a CodeBlock: indented or fenced. */
value class CodeBlockKind(val id: Int) {
    /** String returns a human-readable name of the CodeBlockKind. */
    override fun toString(): String = when (id) {
        1 -> "Indented"
        2 -> "Fenced"
        else -> "Unknown"
    }
}

/** CodeBlockKindIndented indicates an indented code block (4-space or tab indent). */
val CodeBlockKindIndented = CodeBlockKind(1)

/** CodeBlockKindFenced indicates a fenced code block (``` or ~~~). */
val CodeBlockKindFenced = CodeBlockKind(2)

private fun isCodeBlockInfoSpace(c: Byte): Boolean = isSpace(c) || c == 0x0b.toByte() || c == 0x0c.toByte()

/**
 * A CodeBlock struct represents a code block of Markdown text.
 *
 * `CodeBlock(kind, value, info)` is upstream's `NewCodeBlock(kind, value, WithCodeBlockInfo(info))`.
 */
class CodeBlock(
    /** CodeBlockKind indicates whether this is an indented or fenced code block. */
    var codeBlockKind: CodeBlockKind,
    /** Value holds the raw content of this code block for rendering. */
    var value: Lines,
    /** Info is the info string of a fenced code block (e.g. language identifier). It is empty for indented code blocks. */
    var info: SingleLineValue = SingleLineValue(),
) : TerminalBlockNode() {
    /**
     * Language returns the language extracted from the info string.
     * Language returns null if there is no info string.
     */
    fun language(source: ByteArray): String? = languageBytes(source)?.let { bytesToReadOnlyString(it) }

    /** [language] as bytes, a view of the source unless the info string has escapes (the renderer writes them, no string needed). */
    internal fun languageBytes(source: ByteArray): ByteArray? {
        val b = info.decoded(source)
        if (b.size == 0) return null
        var start = 0
        while (start < b.size && isCodeBlockInfoSpace(b[start])) {
            start++
        }
        var end = start
        while (end < b.size && !isCodeBlockInfoSpace(b[end])) {
            end++
        }
        return b.view(start, end)
    }

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump {
        val m = HashMap<String, Any?>()
        m["CodeBlockKind"] = codeBlockKind.toString()
        m["Value"] = value
        if (!info.isEmpty()) {
            m["Info"] = info
        }
        return NodeDump(this, m)
    }

    override val kind: NodeKind get() = KindCodeBlock
}

/** KindCodeBlock is a NodeKind of the CodeBlock node. */
val KindCodeBlock = newNodeKind("CodeBlock")

/** A Blockquote struct represents an blockquote block of Markdown text. */
class Blockquote : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindBlockquote
}

/** KindBlockquote is a NodeKind of the Blockquote node. */
val KindBlockquote = newNodeKind("Blockquote")

/**
 * A List struct represents a list of Markdown text.
 *
 * The Kotlin class is `ListBlock` so that `List` still names kotlin.collections.List in this package; the Go type is `List` as upstream.
 */
@GoName("List")
class ListBlock(
    /** Marker is a marker character like '-', '+', ')' and '.'. */
    var marker: Byte,
) : BaseBlock() {
    /** IsTight is a true if this list is a 'tight' list. See https://spec.commonmark.org/0.30/#loose for details. */
    var isTight: Boolean = true

    /** Start is an initial number of this ordered list. If this list is not an ordered list, Start is 0. */
    var start: Int = 0

    /** IsOrdered returns true if this list is an ordered list, otherwise false. */
    fun isOrdered(): Boolean = marker == '.'.b || marker == ')'.b

    /** CanContinue returns true if this list can continue with the given marker character and orderedness, otherwise false. */
    fun canContinue(marker: Byte, isOrdered: Boolean): Boolean = marker == this.marker && isOrdered == isOrdered()

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump {
        val m = HashMap<String, Any?>()
        m["Ordered"] = isOrdered()
        m["Marker"] = byteArrayOf(marker).decodeToString()
        m["Tight"] = isTight
        if (isOrdered()) {
            m["Start"] = start
        }
        return NodeDump(this, m)
    }

    override val kind: NodeKind get() = KindList
}

/** KindList is a NodeKind of the List node. */
val KindList = newNodeKind("List")

/** A ListItem struct represents a list item of Markdown text. */
class ListItem : BaseBlock() {
    /**
     * Offset is the content indentation offset used by the parser to continue parsing subsequent lines of this list item.
     * It is set by the list parser and is not meaningful when constructing an AST programmatically.
     */
    var offset: Int = 0

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindListItem
}

/** KindListItem is a NodeKind of the ListItem node. */
val KindListItem = newNodeKind("ListItem")

/**
 * HTMLBlockKind represents the kind of an HTMLBlock.
 * See https://spec.commonmark.org/0.30/#html-blocks
 */
value class HTMLBlockKind(val id: Int) {
    /** String returns a human-readable name of the HTMLBlockKind. */
    override fun toString(): String = if (id in 1..7) "Kind$id" else "Unknown"
}

/** HTMLBlockKind1 represents type 1 html blocks. */
val HTMLBlockKind1 = HTMLBlockKind(1)

/** HTMLBlockKind2 represents type 2 html blocks. */
val HTMLBlockKind2 = HTMLBlockKind(2)

/** HTMLBlockKind3 represents type 3 html blocks. */
val HTMLBlockKind3 = HTMLBlockKind(3)

/** HTMLBlockKind4 represents type 4 html blocks. */
val HTMLBlockKind4 = HTMLBlockKind(4)

/** HTMLBlockKind5 represents type 5 html blocks. */
val HTMLBlockKind5 = HTMLBlockKind(5)

/** HTMLBlockKind6 represents type 6 html blocks. */
val HTMLBlockKind6 = HTMLBlockKind(6)

/** HTMLBlockKind7 represents type 7 html blocks. */
val HTMLBlockKind7 = HTMLBlockKind(7)

/** An HTMLBlock struct represents an html block of Markdown text. */
class HTMLBlock(
    /** HTMLBlockKind is the kind of this html block. */
    var htmlBlockKind: HTMLBlockKind,
) : TerminalBlockNode() {
    /** Value holds the raw HTML content of this block for rendering. */
    var value: Lines = Lines()

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(
        this,
        mapOf("HTMLBlockKind" to htmlBlockKind.toString(), "Value" to value),
    )

    override val kind: NodeKind get() = KindHTMLBlock
}

/** KindHTMLBlock is a NodeKind of the HTMLBlock node. */
val KindHTMLBlock = newNodeKind("HTMLBlock")

/**
 * A LinkReferenceDefinition struct represents a link reference definition of Markdown text.
 *
 * `LinkReferenceDefinition(label, destination, title)` is upstream's `NewLinkReferenceDefinition(label, destination, WithLinkTitle(title))`.
 */
class LinkReferenceDefinition(
    /** Label is a label of this link reference definition. */
    var label: MultiLineValue,
    /** Destination is a destination of this link reference definition. */
    var destination: SingleLineValue,
    /** Title is a title of this link reference definition. */
    var title: MultiLineValue = MultiLineValue(),
) : TerminalBlockNode() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(
        this,
        mapOf("Label" to label, "Destination" to destination, "Title" to title),
    )

    override val kind: NodeKind get() = KindLinkReferenceDefinition
}

/** KindLinkReferenceDefinition is a NodeKind of the LinkReferenceDefinition node. */
val KindLinkReferenceDefinition = newNodeKind("LinkReferenceDefinition")
