package goktmark.parser

import goktmark.ast.AutoLink
import goktmark.ast.Node
import goktmark.text.IdentityDecoder
import goktmark.text.Reader
import goktmark.text.SingleLineValue
import goktmark.util.b

private class AutoLinkParser : InlineParser {
    override fun trigger(): ByteArray = byteArrayOf('<'.b)

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        val (peeked, segment) = block.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val rest = line.view(1)
        var stop = scanEmail(rest)
        var isEmail = true
        if (stop < 0) {
            stop = scanURL(rest)
            isEmail = false
        }
        if (stop < 0) return null
        stop++
        if (stop >= line.size || line[stop] != '>'.b) return null
        val textVal = SingleLineValue(IdentityDecoder, "", segment.start, segment.start + stop + 1)
        val labelVal = SingleLineValue(IdentityDecoder, "", segment.start + 1, segment.start + stop)
        block.advance(stop + 1)
        val dest = if (isEmail) {
            SingleLineValue(IdentityDecoder, "mailto:" + line.toGoString(1, stop), 0, 0)
        } else {
            SingleLineValue(IdentityDecoder, "", segment.start + 1, segment.start + stop)
        }
        return AutoLink(dest, labelVal, textVal)
    }
}

private val defaultAutoLinkParser: InlineParser = AutoLinkParser()

/** NewAutoLinkParser returns a new InlineParser that parses autolinks surrounded by '<' and '>' . */
fun newAutoLinkParser(): InlineParser = defaultAutoLinkParser
