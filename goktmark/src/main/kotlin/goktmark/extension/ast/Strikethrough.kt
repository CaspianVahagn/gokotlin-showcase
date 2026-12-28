// Package ast defines AST nodes that represents extension's elements.
package goktmark.extension.ast

import goktmark.ast.BaseInline
import goktmark.ast.NodeDump
import goktmark.ast.NodeKind
import goktmark.ast.newNodeKind

/** A Strikethrough struct represents a strikethrough of GFM text. */
class Strikethrough : BaseInline() {
    /** Dump implements Node.Dump. */
    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)

    override val kind: NodeKind get() = KindStrikethrough
}

/** KindStrikethrough is a NodeKind of the Strikethrough node. */
val KindStrikethrough = newNodeKind("Strikethrough")
