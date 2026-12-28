package goktmark.parser

import goktmark.ast.CodeBlock
import goktmark.ast.CodeBlockKindFenced
import goktmark.ast.Node
import goktmark.text.Lines
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.text.SingleLineValue
import goktmark.util.b
import goktmark.util.firstNonSpacePosition
import goktmark.util.indentPositionPadding
import goktmark.util.indentWidth
import goktmark.util.indexByte
import goktmark.util.isBlank
import goktmark.util.trimLeftSpaceLength
import goktmark.util.trimRightSpaceLength

/**
 * The open fence (upstream's fenceData, a new one per fence). The context only ever holds the fence opened last, so one holder
 * per context, under [fenceDataHolderKey], is reused for every fence.
 */
private class FenceData {
    var char: Byte = 0
    var indent = 0
    var length = 0
    var node: Node? = null
}

private val fencedCodeBlockInfoKey = newContextKey()

private val fenceDataHolderKey = newContextKey()

private class FencedCodeBlockParser : BlockParser {
    override fun trigger(): ByteArray = byteArrayOf('~'.b, '`'.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val pos = pc.blockOffset()
        if (pos < 0 || line[pos] != '`'.b && line[pos] != '~'.b) return null
        val findent = pos
        val fenceChar = line[pos]
        var i = pos
        while (i < line.size && line[i] == fenceChar) {
            i++
        }
        val oFenceLength = i - pos
        if (oFenceLength < 3) return null
        var info: SingleLineValue? = null
        if (i < line.size - 1) {
            val rest = line.view(i)
            val left = trimLeftSpaceLength(rest)
            val right = trimRightSpaceLength(rest)
            if (left < rest.size - right) {
                val infoStart = segment.start - segment.padding + i + left
                val infoStop = segment.stop - right
                val value = rest.view(left, rest.size - right)
                if (fenceChar == '`'.b && indexByte(value, 0, '`'.b) > -1) {
                    return null
                } else if (infoStart != infoStop) {
                    info = SingleLineValue(reader.decoder(), "", infoStart, infoStop)
                }
            }
        }
        val node = CodeBlock(CodeBlockKindFenced, Lines(), info ?: SingleLineValue())
        val fdata = pc.get(fenceDataHolderKey) as? FenceData ?: FenceData().also { pc.set(fenceDataHolderKey, it) }
        fdata.char = fenceChar
        fdata.indent = findent
        fdata.length = oFenceLength
        fdata.node = node
        pc.set(fencedCodeBlockInfoKey, fdata)
        return node to NoChildren
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val fdata = pc.get(fencedCodeBlockInfoKey) as FenceData

        val (w, wpos) = indentWidth(line, reader.lineOffset())
        if (w < 4) {
            var i = wpos
            while (i < line.size && line[i] == fdata.char) {
                i++
            }
            val length = i - wpos
            if (length >= fdata.length && isBlank(line.view(i))) {
                reader.advanceToEOL()
                return Close
            }
        }
        var (pos, padding) = indentPositionPadding(line, reader.lineOffset(), segment.padding, fdata.indent)
        if (pos < 0) {
            pos = maxOf(0, firstNonSpacePosition(line)) - segment.padding
            padding = 0
        }
        // forceNewline: EOF as newline; if code block line starts with a tab, keep a tab as it is.
        if (padding != 0 && leadingTabAtIndent(reader, fdata.indent)) {
            (node as CodeBlock).value.appendSegment(Segment(segment.start + pos - 1, segment.stop, 0, true))
        } else {
            (node as CodeBlock).value.appendSegment(Segment(segment.start + pos, segment.stop, padding, true))
        }
        reader.advanceToEOL()
        return Continue or NoChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        val fdata = pc.get(fencedCodeBlockInfoKey) as FenceData
        if (fdata.node === node) {
            pc.set(fencedCodeBlockInfoKey, null)
        }
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

private val defaultFencedCodeBlockParser: BlockParser = FencedCodeBlockParser()

/** NewFencedCodeBlockParser returns a new BlockParser that parses fenced code blocks. */
fun newFencedCodeBlockParser(): BlockParser = defaultFencedCodeBlockParser
