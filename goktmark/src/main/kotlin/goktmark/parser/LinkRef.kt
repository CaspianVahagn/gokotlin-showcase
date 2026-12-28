package goktmark.parser

import goktmark.ast.BlockNode
import goktmark.ast.LinkReferenceDefinition
import goktmark.ast.Paragraph
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.text.newBlockReader
import goktmark.util.b
import goktmark.util.indentWidth
import goktmark.util.isBlank
import goktmark.util.isSpace

private class LinkReferenceParagraphTransformerImpl : ParagraphTransformer {
    override fun transform(node: Paragraph, reader: Reader, pc: Context) {
        if (!mayStartWithDefinition(node, reader.source())) {
            // no definition can start here: upstream's loop ends at once and only `node.SetSource(lines)` remains
            node.keepSourceAsList()
            return
        }
        var lines: List<Segment> = node.source()
        val block = newBlockReader(reader.source(), lines, reader.decoder())
        val removes = ArrayList<IntArray>()
        while (true) {
            val (ref, start, parsedEnd) = parseLinkReferenceDefinition(block, pc) ?: break
            var end = parsedEnd
            if (start == 0) {
                ref.setBlankPreviousLines(node.hasBlankPreviousLines())
            }
            ref.setPos(lines[start].start)
            node.parent!!.insertBefore(node, ref)
            if (start == end) {
                end++
            }
            removes.add(intArrayOf(start, end))
        }

        var offset = 0
        for (remove in removes) {
            if (lines.size == 0) break
            // lines = lines[0 : remove[0]-offset] + lines[remove[1]-offset:]
            val kept = ArrayList<Segment>()
            for (k in 0 until remove[0] - offset) {
                kept.add(lines[k])
            }
            for (k in remove[1] - offset until lines.size) {
                kept.add(lines[k])
            }
            lines = kept
            offset = remove[1]
        }

        if (lines.size == 0) {
            node.parent!!.removeChild(node)
            return
        }

        node.setSource(lines)
    }
}

/** LinkReferenceParagraphTransformer is a ParagraphTransformer implementation that parses and extracts link reference from paragraphs. */
val LinkReferenceParagraphTransformer: ParagraphTransformer = LinkReferenceParagraphTransformerImpl()

/**
 * False if the first parse of [parseLinkReferenceDefinition] fails at its `[` check: the first byte of the paragraph that is not a
 * space (upstream's SkipSpaces) is something else. True (the full parse decides) for padding or a first line of only spaces.
 */
private fun mayStartWithDefinition(node: Paragraph, source: ByteArray): Boolean {
    val lines = node.sourceList()
    if (lines == null || lines.size == 0 || lines.padding(0) != 0) return true
    val stop = lines.stop(0)
    var i = lines.start(0)
    while (i < stop && isSpace(source[i])) {
        i++
    }
    return i == stop || source[i] == '['.b
}

/** A parsed definition and its first and last line, null for none (upstream: `nil, -1, -1`; the Go is upstream's three results). */
private fun parseLinkReferenceDefinition(block: Reader, pc: Context): Triple<BlockNode, Int, Int>? {
    block.skipSpaces()
    val (line, _) = block.peekLine()
    if (line == null) return null
    val (startLine, _) = block.position()
    var (width, pos) = indentWidth(line, 0)
    if (width > 3) return null
    if (width != 0) {
        pos++
    }
    if (line[pos] != '['.b) return null
    block.advance(pos + 1)
    val labelVal = findClosure(block, '['.b, ']'.b) ?: return null
    if (isBlank(labelVal.bytes(block.source()))) return null
    if (block.peek() != ':'.b) return null
    block.advance(1)
    block.skipSpaces()
    val destination = parseLinkDestination(block) ?: return null
    val (nextLine, _) = block.peekLine()
    val isNewLine = nextLine == null || isBlank(nextLine)

    val (endLine, _) = block.position()
    val (_, spaces, _) = block.skipSpaces()
    val opener = block.peek()
    if (opener != '"'.b && opener != '\''.b && opener != '('.b) {
        if (!isNewLine) return null
        val ref = LinkReferenceDefinition(labelVal, destination)
        pc.addLinkDefinition(newLinkDefinitionFromNode(ref, block.source()))
        return Triple(ref, startLine, endLine + 1)
    }
    if (spaces == 0) return null
    val (savedLine, savedPos) = block.position()
    block.advance(1)
    var closer = opener
    if (opener == '('.b) {
        closer = ')'.b
    }
    val titleVal = findClosure(block, opener, closer)
    if (titleVal == null) {
        if (!isNewLine) return null
        val ref = LinkReferenceDefinition(labelVal, destination)
        pc.addLinkDefinition(newLinkDefinitionFromNode(ref, block.source()))
        block.setPosition(savedLine, savedPos)
        return Triple(ref, startLine, endLine + 1)
    }

    val (titleLine, _) = block.peekLine()
    if (titleLine != null && !isBlank(titleLine)) {
        if (!isNewLine) return null
        block.setPosition(savedLine, savedPos)
        val ref = LinkReferenceDefinition(labelVal, destination)
        pc.addLinkDefinition(newLinkDefinitionFromNode(ref, block.source()))
        return Triple(ref, startLine, endLine + 1)
    }

    val (titleEndLine, _) = block.position()
    val ref = LinkReferenceDefinition(labelVal, destination, titleVal)
    pc.addLinkDefinition(newLinkDefinitionFromNode(ref, block.source()))
    return Triple(ref, startLine, titleEndLine + 1)
}
