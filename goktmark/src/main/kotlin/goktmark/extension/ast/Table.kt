package goktmark.extension.ast

import goktmark.ast.BaseBlock
import goktmark.ast.NodeDump
import goktmark.ast.NodeKind
import goktmark.ast.newNodeKind

/** Alignment is a text alignment of table cells. */
value class Alignment(val id: Int) {
    override fun toString(): String = when (id) {
        1 -> "left"
        2 -> "right"
        3 -> "center"
        4 -> "none"
        else -> ""
    }
}

/** AlignLeft indicates text should be left justified. */
val AlignLeft = Alignment(1)

/** AlignRight indicates text should be right justified. */
val AlignRight = Alignment(2)

/** AlignCenter indicates text should be centered. */
val AlignCenter = Alignment(3)

/** AlignNone indicates text should be aligned by default manner. */
val AlignNone = Alignment(4)

/** A Table struct represents a table of Markdown(GFM) text. */
class Table : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindTable
}

/** KindTable is a NodeKind of the Table node. */
val KindTable = newNodeKind("Table")

/** A TableRow struct represents a table row of Markdown(GFM) text. */
class TableRow : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindTableRow
}

/** KindTableRow is a NodeKind of the TableRow node. */
val KindTableRow = newNodeKind("TableRow")

/** A TableHeader struct represents a table header of Markdown(GFM) text. */
class TableHeader : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindTableHeader
}

/** KindTableHeader is a NodeKind of the TableHeader node. */
val KindTableHeader = newNodeKind("TableHeader")

/** A TableCell struct represents a table cell of Markdown(GFM) text (upstream's `NewTableCell(alignment)` is the constructor). */
class TableCell(var alignment: Alignment) : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, mapOf("Alignment" to alignment.toString()))

    override val kind: NodeKind get() = KindTableCell
}

/** KindTableCell is a NodeKind of the TableCell node. */
val KindTableCell = newNodeKind("TableCell")

/** A TableBody struct represents a table body of Markdown(GFM) text. */
class TableBody : BaseBlock() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindTableBody
}

/** KindTableBody is a NodeKind of the TableBody node. */
val KindTableBody = newNodeKind("TableBody")
