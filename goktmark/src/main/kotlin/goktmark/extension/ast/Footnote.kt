package goktmark.extension.ast

import goktmark.ast.BaseBlock
import goktmark.ast.BaseInline
import goktmark.ast.NodeDump
import goktmark.ast.NodeKind
import goktmark.ast.newNodeKind
import goktmark.text.SingleLineValue

/**
 * A FootnoteReference struct represents a reference to a footnote definition in Markdown (PHP Markdown Extra) text.
 * Upstream's `NewFootnoteReference(label)` is the constructor.
 */
class FootnoteReference(
    /** Label is the label of the footnote reference (e.g. "1" for [^1]). */
    var label: SingleLineValue,
) : BaseInline() {
    /**
     * Index is the display index of the referenced FootnoteDefinition. This is set by the footnote inline parser after the reference
     * is registered via Footnotes.AddReference.
     */
    var index = -1

    /** RefIndex is the position of this reference among all references to the same FootnoteDefinition (0-based). */
    var refIndex = -1

    /** FirstRune implements [goktmark.ast.InlineNode].firstRune. */
    override fun firstRune(source: ByteArray): Pair<Char, Boolean> {
        if (index < 0) return '\u0000' to false
        return index.toString()[0] to true
    }

    /** LastRune implements [goktmark.ast.InlineNode].lastRune. */
    override fun lastRune(source: ByteArray): Pair<Char, Boolean> {
        if (index < 0) return '\u0000' to false
        return '0' + index % 10 to true
    }

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, mapOf("Label" to label, "Index" to index, "RefIndex" to refIndex))

    override val kind: NodeKind get() = KindFootnoteReference
}

/** KindFootnoteReference is a NodeKind of the FootnoteReference node. */
val KindFootnoteReference = newNodeKind("FootnoteReference")

/**
 * A FootnoteDefinition struct represents a footnote definition in Markdown (PHP Markdown Extra) text.
 * Upstream's `NewFootnoteDefinition(label)` is the constructor.
 */
class FootnoteDefinition(
    /** Label is the label of the footnote definition (e.g. "1" for [^1]: ...). */
    var label: SingleLineValue,
) : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, mapOf("Label" to label))

    override val kind: NodeKind get() = KindFootnoteDefinition
}

/** KindFootnoteDefinition is a NodeKind of the FootnoteDefinition node. */
val KindFootnoteDefinition = newNodeKind("FootnoteDefinition")
