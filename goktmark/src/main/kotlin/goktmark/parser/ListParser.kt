// list.go (the Kotlin file is not List.kt: that name reads like kotlin.collections.List)
package goktmark.parser

import goktmark.ast.BlockNode
import goktmark.ast.ListBlock
import goktmark.ast.ListItem
import goktmark.ast.Node
import goktmark.ast.isParagraph
import goktmark.text.Reader
import goktmark.util.b
import goktmark.util.indentWidth
import goktmark.util.indentWidthN
import goktmark.util.isBlank
import goktmark.util.isNumeric

internal const val NOT_LIST = 0
internal const val BULLET_LIST = 1
internal const val ORDERED_LIST = 2

internal val skipListParserKey = newContextKey()
private val tbCacheKey = newContextKey()
internal val emptyListItemWithBlankLinesKey = newContextKey()
internal val listItemFlagValue: Any = true

internal fun lastOffset(node: Node): Int {
    val lastChild = node.lastChild
    if (lastChild != null) return (lastChild as ListItem).offset
    return 0
}

/**
 * Equivalent to `^(([ ]*)([\-\*\+]))(\s+.*)?\n?$`.FindSubmatchIndex or `^(([ ]*)(\d{1,9}[\.\)]))(\s+.*)?\n?$`.FindSubmatchIndex.
 * Upstream returns ([6]int, listItemType); here the six indices go into [ret] and the type is the result.
 */
// A [6]int is a value in Go. Kotlin has no fixed-size array value, and an IntArray made here and returned would be a heap slice per line,
// so the caller passes its IntArray(6), which stays on its stack.
internal fun parseListItem(line: ByteArray, ret: IntArray): Int {
    var i = 0
    val l = line.size
    while (i < l && line[i] == ' '.b) {
        i++
    }
    if (i > 3) return NOT_LIST
    ret[0] = 0
    ret[1] = i
    ret[2] = i
    val typ: Int
    if (i < l && (line[i] == '-'.b || line[i] == '*'.b || line[i] == '+'.b)) {
        i++
        ret[3] = i
        typ = BULLET_LIST
    } else if (i < l) {
        while (i < l && isNumeric(line[i])) {
            i++
        }
        ret[3] = i
        if (ret[3] == ret[2] || ret[3] - ret[2] > 9) return NOT_LIST
        if (i < l && (line[i] == '.'.b || line[i] == ')'.b)) {
            i++
            ret[3] = i
        } else {
            return NOT_LIST
        }
        typ = ORDERED_LIST
    } else {
        return NOT_LIST
    }
    if (i < l && line[i] != '\n'.b) {
        val (w, _) = indentWidth(line.view(i), 0)
        if (w == 0) return NOT_LIST
    }
    if (i >= l) {
        ret[4] = -1
        ret[5] = -1
        return typ
    }
    ret[4] = i
    ret[5] = line.size
    if (line[ret[5] - 1] == '\n'.b && line[i] != '\n'.b) {
        ret[5]--
    }
    return typ
}

internal fun calcListOffset(line: ByteArray, match: IntArray): Int {
    var offset: Int
    if (match[4] < 0 || isBlank(line.view(match[4]))) { // list item starts with a blank line
        offset = 1
    } else {
        val (w, _) = indentWidth(line.view(match[4]), match[4])
        offset = w
        if (offset > 4) { // offseted codeblock
            offset = 1
        }
    }
    return offset
}

/** strconv.Atoi of 1 to 9 ASCII digits. */
private fun atoiDigits(b: ByteArray, from: Int, to: Int): Int {
    var v = 0
    for (k in from until to) {
        v = v * 10 + (b[k] - '0'.b)
    }
    return v
}

private class ListParser : BlockParser {
    override fun trigger(): ByteArray = LIST_TRIGGER

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val last = pc.lastOpenedBlock()?.node
        if (last is ListBlock || pc.get(skipListParserKey) != null) {
            pc.set(skipListParserKey, null)
            return null
        }
        val (peeked, _) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val match = IntArray(6)
        val typ = parseListItem(line, match)
        if (typ == NOT_LIST) return null
        var start = -1
        if (typ == ORDERED_LIST) {
            start = atoiDigits(line, match[2], match[3] - 1)
        }

        if (isParagraph(last) && last!!.parent === parent) {
            // we allow only lists starting with 1 to interrupt paragraphs.
            if (typ == ORDERED_LIST && start != 1) return null
            // an empty list item cannot interrupt a paragraph:
            if (match[4] < 0 || isBlank(line.view(match[4], match[5]))) return null
        }

        val marker = line[match[3] - 1]
        val node = ListBlock(marker)
        if (start > -1) {
            node.start = start
        }
        pc.set(emptyListItemWithBlankLinesKey, null)
        return node to HasChildren
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        val list = node as ListBlock
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        if (reader.isBlankLine()) {
            if (!node.lastChild!!.hasChildren()) {
                pc.set(emptyListItemWithBlankLinesKey, listItemFlagValue)
            }
            return Continue or HasChildren
        }

        // "offset" means a width that bar indicates.
        //    -  aaaaaaaa
        // |----|
        //
        // If the indent is less than the last offset like
        // - a
        //  - b          <--- current line
        // it maybe a new child of the list.
        //
        // Empty list items can have multiple blanklines
        //
        // -             <--- 1st item is an empty thus "offset" is unknown
        //
        //
        //   -           <--- current line
        //
        // -> 1 list with 2 blank items
        //
        // So if the last item is an empty, it maybe a new child of the list.
        //
        val offset = lastOffset(node)
        val lastIsEmpty = !node.lastChild!!.hasChildren()
        val (indent, _) = indentWidthN(line, reader.lineOffset(), maxOf(offset, 4))

        val emptyWithBlankLines = lastIsEmpty && pc.get(emptyListItemWithBlankLinesKey) != null

        if (indent < offset || emptyWithBlankLines) {
            if (indent < 4) {
                val match = IntArray(6)
                val typ = parseListItem(line, match)
                if (typ != NOT_LIST && match[1] - offset < 4) {
                    val marker = line[match[3] - 1]
                    if (!list.canContinue(marker, typ == ORDERED_LIST)) return Close
                    // Thematic Breaks take precedence over lists
                    val tb = pc.computeIfAbsent(tbCacheKey) { PosCache() } as PosCache
                    var isTb = false
                    if (segment.stop > tb.pos) {
                        isTb = isThematicBreak(line.view(match[3] - 1), 0)
                        tb.pos = segment.stop
                    }
                    if (isTb) {
                        var isHeading = false
                        val last = pc.lastOpenedBlock()?.node
                        if (isParagraph(last)) {
                            val c = matchesSetextHeadingBar(line.view(match[3] - 1))
                            if (c == '-'.b) {
                                isHeading = true
                            }
                        }
                        if (!isHeading) return Close
                    }
                    return Continue or HasChildren
                }
            }
            if (!lastIsEmpty) return Close
        }

        if (lastIsEmpty && indent < offset) return Close

        // Non empty items can not exist next to an empty list item with blank lines. So we need to close the current list
        //
        // -
        //
        //   foo
        //
        // -> 1 list with 1 blank items and 1 paragraph
        if (pc.get(emptyListItemWithBlankLinesKey) != null) return Close
        return Continue or HasChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        val list = node as ListBlock

        var c = node.firstChild
        while (c != null && list.isTight) {
            val fc = c.firstChild
            if (fc != null && fc !== c.lastChild) {
                var c1 = fc.nextSibling
                while (c1 != null) {
                    if ((c1 as BlockNode).hasBlankPreviousLines()) {
                        list.isTight = false
                        break
                    }
                    c1 = c1.nextSibling
                }
            }
            if (c !== node.firstChild) {
                if ((c as BlockNode).hasBlankPreviousLines()) {
                    list.isTight = false
                }
            }
            c = c.nextSibling
        }
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

internal val LIST_TRIGGER = byteArrayOf('-'.b, '+'.b, '*'.b, '0'.b, '1'.b, '2'.b, '3'.b, '4'.b, '5'.b, '6'.b, '7'.b, '8'.b, '9'.b)

private val defaultListParser: BlockParser = ListParser()

/** NewListParser returns a new BlockParser that parses lists. This parser must take precedence over the ListItemParser. */
fun newListParser(): BlockParser = defaultListParser
