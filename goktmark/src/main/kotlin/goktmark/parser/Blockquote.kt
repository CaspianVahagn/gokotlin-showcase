package goktmark.parser

import goktmark.ast.Blockquote
import goktmark.ast.Node
import goktmark.text.Reader
import goktmark.util.b
import goktmark.util.indentWidthN
import goktmark.util.tabWidth

private class BlockquoteParser : BlockParser {
    private fun process(reader: Reader): Boolean {
        val (peeked, _) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val (w, p) = indentWidthN(line, reader.lineOffset(), 4)
        var pos = p
        if (w > 3 || pos >= line.size || line[pos] != '>'.b) return false
        pos++
        if (pos >= line.size || line[pos] == '\n'.b) {
            reader.advance(pos)
            return true
        }
        reader.advance(pos)
        if (line[pos] == ' '.b || line[pos] == '\t'.b) {
            var padding = 0
            if (line[pos] == '\t'.b) {
                padding = tabWidth(reader.lineOffset()) - 1
            }
            reader.advanceAndSetPadding(1, padding)
        }
        return true
    }

    override fun trigger(): ByteArray = byteArrayOf('>'.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? =
        if (process(reader)) Blockquote() to HasChildren else null

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State = if (process(reader)) Continue or HasChildren else Close

    override fun close(node: Node, reader: Reader, pc: Context) {
        // nothing to do
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

private val defaultBlockquoteParser: BlockParser = BlockquoteParser()

/** NewBlockquoteParser returns a new BlockParser that parses blockquotes. */
fun newBlockquoteParser(): BlockParser = defaultBlockquoteParser
