package goktmark.parser

import goktmark.ast.Node
import goktmark.ast.Paragraph
import goktmark.text.Reader
import goktmark.util.isBlank

private class ParagraphParser : BlockParser {
    override fun trigger(): ByteArray? = null

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val (line, segment) = reader.peekLine()
        if (line == null || isBlank(line)) return null
        val node = Paragraph()
        node.appendSource(segment.trimLeftSpace(reader.source()))
        reader.advanceToEOL()
        return node to NoChildren
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        val (line, segment) = reader.peekLine()
        if (line == null || isBlank(line)) return Close
        (node as Paragraph).appendSource(segment.trimLeftSpace(reader.source()))
        reader.advanceToEOL()
        return Continue or NoChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        val para = node as Paragraph
        val length = para.sourceLen()
        if (length != 0) {
            // trim trailing spaces
            para.sourceList()!!.trimRightSpace(length - 1, reader.source())
        }
        if (length == 0) {
            node.parent!!.removeChild(node)
            return
        }
    }

    override fun canInterruptParagraph(): Boolean = false

    override fun canAcceptIndentedLine(): Boolean = false
}

private val defaultParagraphParser: BlockParser = ParagraphParser()

/** NewParagraphParser returns a new BlockParser that parses paragraphs. */
fun newParagraphParser(): BlockParser = defaultParagraphParser
