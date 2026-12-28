package goktmark.parser

import goktmark.ast.CodeBlock
import goktmark.ast.CodeBlockKindIndented
import goktmark.ast.Node
import goktmark.text.Lines
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.util.indentPositionPadding
import goktmark.util.isBlank

private class CodeBlockParser : BlockParser {
    override fun trigger(): ByteArray? = null

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val (pos, padding) = indentPositionPadding(line, reader.lineOffset(), segment.padding, 4)
        if (pos < 0 || isBlank(line)) return null
        val node = CodeBlock(CodeBlockKindIndented, Lines())
        // if code block line starts with a tab, keep a tab as it is.
        if (padding != 0 && leadingTabAtIndent(reader, 0)) {
            node.value.appendSegment(Segment(segment.start + pos - 1, segment.stop, 0, true))
        } else {
            node.value.appendSegment(Segment(segment.start + pos, segment.stop, padding, true))
        }
        reader.advanceToEOL()
        return node to NoChildren
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        val cb = node as CodeBlock
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val (pos, padding) = indentPositionPadding(line, reader.lineOffset(), segment.padding, 4)

        if (isBlank(line) && pos < 0) {
            cb.value.appendSegment(Segment(segment.stop - 1, segment.stop))
        } else if (pos < 0) {
            return Close
        } else if (padding != 0 && leadingTabAtIndent(reader, 0)) {
            // if code block line starts with a tab, keep a tab as it is.
            cb.value.appendSegment(Segment(segment.start + pos - 1, segment.stop, 0, true))
        } else {
            cb.value.appendSegment(Segment(segment.start + pos, segment.stop, padding, true))
        }
        reader.advanceToEOL()
        return Continue or NoChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        // trim trailing blank lines
        val cb = node as CodeBlock
        val segments = cb.value.segmentList()!!
        var length = segments.size - 1
        val source = reader.source()
        var trimmed = false
        while (length >= 0) {
            if (segments.isBlank(length, source)) {
                length--
                trimmed = true
            } else {
                break
            }
        }
        if (!trimmed) return

        cb.value.truncate(length + 1)
    }

    override fun canInterruptParagraph(): Boolean = false

    override fun canAcceptIndentedLine(): Boolean = true
}

private val defaultCodeBlockParser: BlockParser = CodeBlockParser()

/** NewCodeBlockParser returns a new BlockParser that parses code blocks. */
fun newCodeBlockParser(): BlockParser = defaultCodeBlockParser

/**
 * Upstream's preserveLeadingTabInCodeBlock(segment, reader, indent) tests this and then changes `*segment` to start one byte
 * earlier, at the tab, with padding 0: true if the tab before the current position starts at the indent (a Kotlin parameter cannot
 * be the pointer that upstream passes).
 */
internal fun leadingTabAtIndent(reader: Reader, indent: Int): Boolean {
    val offsetWithPadding = reader.lineOffset() + indent
    val (sl, ss) = reader.position()
    reader.setPosition(sl, Segment(ss.start - 1, ss.stop))
    val atIndent = offsetWithPadding == reader.lineOffset()
    reader.setPosition(sl, ss)
    return atIndent
}
