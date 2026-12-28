package goktmark.parser

import goktmark.ast.ListBlock
import goktmark.ast.ListItem
import goktmark.ast.Node
import goktmark.text.Reader
import goktmark.util.indentPosition
import goktmark.util.indentWidthN
import goktmark.util.isBlank

private class ListItemParser : BlockParser {
    override fun trigger(): ByteArray = LIST_TRIGGER

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        if (parent !is ListBlock) { // list item must be a child of a list
            return null
        }
        val offset = lastOffset(parent)
        val (peeked, _) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val match = IntArray(6)
        val typ = parseListItem(line, match)
        if (typ == NOT_LIST) return null
        if (match[1] - offset > 3) return null

        pc.set(emptyListItemWithBlankLinesKey, null)

        val itemOffset = calcListOffset(line, match)
        val node = ListItem()
        node.offset = match[3] + itemOffset
        if (match[4] < 0 || isBlank(line.view(match[4], match[5]))) return node to NoChildren

        val (pos, padding) = indentPosition(line.view(match[4]), match[4], itemOffset)
        val child = match[3] + pos
        reader.advanceAndSetPadding(child, padding)
        return node to HasChildren
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        val (peeked, _) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        if (reader.isBlankLine()) {
            reader.advanceToEOL()
            return Continue or HasChildren
        }

        val offset = lastOffset(node.parent!!)
        val isEmpty = !node.hasChildren() && pc.get(emptyListItemWithBlankLinesKey) != null
        val (indent, _) = indentWidthN(line, reader.lineOffset(), maxOf(offset, 4))
        if ((isEmpty || indent < offset) && indent < 4) {
            val match = IntArray(6)
            val typ = parseListItem(line, match)
            // new list item found
            if (typ != NOT_LIST) {
                pc.set(skipListParserKey, listItemFlagValue)
                return Close
            }
            if (!isEmpty) return Close
        }
        val (pos, padding) = indentPosition(line, reader.lineOffset(), offset)
        reader.advanceAndSetPadding(pos, padding)

        return Continue or HasChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        // nothing to do
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

private val defaultListItemParser: BlockParser = ListItemParser()

/** NewListItemParser returns a new BlockParser that parses list items. */
fun newListItemParser(): BlockParser = defaultListItemParser
