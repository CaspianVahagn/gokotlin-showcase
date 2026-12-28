package goktmark.parser

import goktmark.ast.Heading
import goktmark.ast.HeadingKindSetext
import goktmark.ast.Node
import goktmark.ast.Paragraph
import goktmark.ast.isParagraph
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.util.b
import goktmark.util.isSpace
import goktmark.util.trimLeftLength
import goktmark.util.trimRightSpaceLength

private val temporaryParagraphKey = newContextKey()

private val SPACE_BYTES = byteArrayOf(' '.b)
private val EQUALS_BYTES = byteArrayOf('='.b)
private val MINUS_BYTES = byteArrayOf('-'.b)

/** The bar character ('=' or '-') if the line is a setext heading underline, 0 otherwise (upstream: (byte, bool)). */
internal fun matchesSetextHeadingBar(line: ByteArray): Byte {
    var start = 0
    var end = line.size
    val space = trimLeftLength(line, SPACE_BYTES)
    if (space > 3) return 0
    start += space
    val level1 = trimLeftLength(line.view(start, end), EQUALS_BYTES)
    var c = '='.b
    var level2 = 0
    if (level1 == 0) {
        level2 = trimLeftLength(line.view(start, end), MINUS_BYTES)
        c = '-'.b
    }
    if (isSpace(line[end - 1])) {
        end -= trimRightSpaceLength(line.view(start, end))
    }
    if ((level1 <= 0 || start + level1 != end) && (level2 <= 0 || start + level2 != end)) return 0
    return c
}

private class SetextHeadingParser(private val config: HeadingConfig) : BlockParser {
    override fun trigger(): ByteArray = byteArrayOf('-'.b, '='.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val last = pc.lastOpenedBlock()?.node ?: return null
        if (last !is Paragraph || last.parent !== parent) return null
        val (line, segment) = reader.peekLine()
        val c = matchesSetextHeadingBar(line ?: EMPTY_BYTES)
        if (c == 0.toByte()) return null
        var level = 1
        if (c == '-'.b) {
            level = 2
        }
        val node = Heading(level, HeadingKindSetext)
        node.appendSource(segment)
        pc.set(temporaryParagraphKey, last)
        return node to (NoChildren or RequireParagraph)
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State = Close

    override fun close(node: Node, reader: Reader, pc: Context) {
        val heading = node as Heading
        var segment = heading.sourceAt(0)
        heading.setSource(emptyList())
        val tmp = pc.get(temporaryParagraphKey) as Paragraph
        pc.set(temporaryParagraphKey, null)
        if (tmp.sourceLen() == 0) {
            val next = heading.nextSibling
            segment = segment.trimLeftSpace(reader.source())
            if (next == null || !isParagraph(next)) {
                val para = Paragraph()
                para.appendSource(segment)
                heading.parent!!.insertAfter(heading, para)
            } else {
                val p = next as Paragraph
                val segs = ArrayList<Segment>()
                segs.add(segment)
                segs.addAll(p.source())
                p.setSource(segs)
            }
            heading.parent!!.removeChild(heading)
        } else {
            heading.setPos(tmp.sourceAt(0).start)
            heading.setSource(tmp.source())
            heading.setBlankPreviousLines(tmp.hasBlankPreviousLines())
            val tp = tmp.parent
            tp?.removeChild(tmp)
        }

        if (config.attribute) {
            parseLastLineAttributes(heading, reader, pc)
        }

        if (config.autoHeadingID) {
            val id = node.attribute("id")
            if (id == null) {
                generateAutoHeadingID(heading, reader, pc)
            } else {
                pc.ids().put(id.bytes(reader.source()))
            }
        }
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

/** NewSetextHeadingParser return a new BlockParser that can parse Setext headings. */
fun newSetextHeadingParser(vararg opts: HeadingOption): BlockParser =
    SetextHeadingParser(HeadingConfig().apply { opts.forEach { it.setHeadingOption(this) } })
