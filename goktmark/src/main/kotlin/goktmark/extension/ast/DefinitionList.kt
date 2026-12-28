package goktmark.extension.ast

import goktmark.ast.BaseBlock
import goktmark.ast.NodeDump
import goktmark.ast.NodeKind
import goktmark.ast.Paragraph
import goktmark.ast.newNodeKind

/** A DefinitionList struct represents a definition list of Markdown (PHPMarkdownExtra) text. */
class DefinitionList : BaseBlock() {
    /** The indentation offset of this definition list (parser-internal; upstream: Offset / SetOffset). */
    var offset = 0

    /** The temporary paragraph associated with this definition list (parser-internal; upstream: TemporaryParagraph / SetTemporaryParagraph). */
    var temporaryParagraph: Paragraph? = null

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    /** Pos implements Node.Pos. */
    override fun pos(): Int {
        val fc = firstChild ?: return -1
        return fc.pos()
    }

    override val kind: NodeKind get() = KindDefinitionList
}

/** KindDefinitionList is a NodeKind of the DefinitionList node. */
val KindDefinitionList = newNodeKind("DefinitionList")

/** A DefinitionTerm struct represents a definition list term of Markdown (PHPMarkdownExtra) text. */
class DefinitionTerm : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    /** Pos implements Node.Pos. */
    override fun pos(): Int = if (sourceLen() == 0) -1 else sourceAt(0).start

    override val kind: NodeKind get() = KindDefinitionTerm
}

/** KindDefinitionTerm is a NodeKind of the DefinitionTerm node. */
val KindDefinitionTerm = newNodeKind("DefinitionTerm")

/** A DefinitionDescription struct represents a definition list description of Markdown (PHPMarkdownExtra) text. */
class DefinitionDescription : BaseBlock() {
    var isTight = false

    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindDefinitionDescription
}

/** KindDefinitionDescription is a NodeKind of the DefinitionDescription node. */
val KindDefinitionDescription = newNodeKind("DefinitionDescription")
