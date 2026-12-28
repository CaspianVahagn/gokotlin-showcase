package goktmark.parser

import goktmark.ast.BlockNode
import goktmark.ast.Heading
import goktmark.ast.HeadingKindATX
import goktmark.ast.KindHeading
import goktmark.ast.Node
import goktmark.text.EOF
import goktmark.text.IdentityDecoder
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.text.newMultiLineValueFromString
import goktmark.text.newReader
import goktmark.util.b
import goktmark.util.isBlank
import goktmark.util.isPunct
import goktmark.util.isSpace
import goktmark.util.trimLeftSpaceLength
import goktmark.util.trimRightSpaceLength

/** A HeadingConfig struct is a data structure that holds configuration of the parsers related to headings. */
class HeadingConfig {
    internal var autoHeadingID = false
    internal var attribute = false
}

/** A HeadingOption interface sets options for heading parsers. */
interface HeadingOption {
    fun setHeadingOption(p: HeadingConfig)
}

/** The option of [withAutoHeadingID]: a parser Option and a HeadingOption. */
class WithAutoHeadingIDOption internal constructor() : Option, HeadingOption {
    override fun setParserOption(c: Config) {
        c.autoHeadingID = true
    }

    override fun setHeadingOption(p: HeadingConfig) {
        p.autoHeadingID = true
    }
}

/** WithAutoHeadingID is a functional option that enables custom heading ids and auto generated heading ids. It can be used as a parser Option and a HeadingOption. */
fun withAutoHeadingID(): WithAutoHeadingIDOption = WithAutoHeadingIDOption()

private class ATXHeadingParser(private val config: HeadingConfig) : BlockParser {
    override fun trigger(): ByteArray = byteArrayOf('#'.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val (peeked, segment) = reader.peekLine()
        var line = peeked ?: EMPTY_BYTES
        val pos = pc.blockOffset()
        if (pos < 0) return null
        var i = pos
        while (i < line.size && line[i] == '#'.b) {
            i++
        }
        val level = i - pos
        if (i == pos || level > 6) return null
        if (i == line.size) { // alone '#' (without a new line character)
            return Heading(level, HeadingKindATX) to NoChildren
        }
        val l = trimLeftSpaceLength(line.view(i))
        if (l == 0) return null

        val start = minOf(i + l, line.size - 1)
        val node = Heading(level, HeadingKindATX)
        var hl = Segment(segment.start + start - segment.padding, segment.start + line.size - segment.padding)
        hl = hl.trimRightSpace(reader.source())
        if (hl.len() == 0) {
            reader.advanceToEOL()
            return node to NoChildren
        }

        if (config.attribute) {
            node.appendSource(hl)
            parseLastLineAttributes(node, reader, pc)
            hl = node.sourceAt(0)
            node.setSource(emptyList())
        }

        // handle closing sequence of '#' characters
        line = hl.bytes(reader.source())
        var stop = line.size
        if (stop != 0) {
            i = stop - 1
            while (line[i] == '#'.b && i > 0) {
                i--
            }
            if (i == 0 && line[0] == '#'.b) { // empty headings like '### ###'
                reader.advanceToEOL()
                return node to NoChildren
            }
            if (i != stop - 1 && isSpace(line[i])) {
                stop = i
                stop -= trimRightSpaceLength(line.view(0, stop))
            }
        }
        node.appendSource(Segment(hl.start, hl.start + stop, hl.padding, hl.forceNewline))
        reader.advanceToEOL()

        return node to NoChildren
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State = Close

    override fun close(node: Node, reader: Reader, pc: Context) {
        if (config.autoHeadingID) {
            val id = node.attribute("id")
            if (id == null) {
                generateAutoHeadingID(node as Heading, reader, pc)
            } else {
                pc.ids().put(id.bytes(reader.source()))
            }
        }
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

/** NewATXHeadingParser return a new BlockParser that can parse ATX headings. */
fun newATXHeadingParser(vararg opts: HeadingOption): BlockParser =
    ATXHeadingParser(HeadingConfig().apply { opts.forEach { it.setHeadingOption(this) } })

internal fun generateAutoHeadingID(node: Heading, reader: Reader, pc: Context) {
    var line = EMPTY_BYTES
    val lastIndex = node.sourceLen() - 1
    if (lastIndex > -1) {
        line = node.sourceList()!!.bytes(lastIndex, reader.source())
    }
    val headingID = pc.ids().generate(line, KindHeading)
    node.setAttribute("id", newMultiLineValueFromString(headingID.toGoString(), IdentityDecoder))
}

internal fun parseLastLineAttributes(node: BlockNode, reader: Reader, pc: Context) {
    val lastIndex = node.sourceLen() - 1
    if (lastIndex < 0) { // empty headings
        return
    }
    var lastLine = node.sourceAt(lastIndex)
    val lr = newReader(reader.source(), reader.decoder())
    lr.setPosition(0, lastLine)

    while (true) {
        val c = lr.peek()
        if (c == EOF || c == '\n'.b) break
        if (c == '\\'.b) {
            lr.advance(1)
            if (isPunct(lr.peek())) {
                lr.advance(1)
            }
            continue
        }
        if (c == '{'.b) {
            val (sl, start) = lr.position()
            val attrs = parseAttributes(lr)
            if (attrs != null) {
                val (nl, _) = lr.peekLine()
                if (nl == null || isBlank(nl)) {
                    for (attr in attrs) {
                        node.setAttribute(attr.name, attr.value)
                    }
                    lastLine = Segment(lastLine.start, start.start, lastLine.padding, lastLine.forceNewline)
                    lastLine = lastLine.trimRightSpace(reader.source())
                    node.setSourceAt(lastIndex, lastLine)
                    return
                }
            }
            lr.setPosition(sl, start)
        }
        lr.advance(1)
    }
}
