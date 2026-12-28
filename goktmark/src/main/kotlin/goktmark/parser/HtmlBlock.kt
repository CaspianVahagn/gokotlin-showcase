package goktmark.parser

import go.bytes.contains
import go.bytes.hasPrefix
import goktmark.ast.HTMLBlock
import goktmark.ast.HTMLBlockKind1
import goktmark.ast.HTMLBlockKind2
import goktmark.ast.HTMLBlockKind3
import goktmark.ast.HTMLBlockKind4
import goktmark.ast.HTMLBlockKind5
import goktmark.ast.HTMLBlockKind6
import goktmark.ast.HTMLBlockKind7
import goktmark.ast.Node
import goktmark.ast.isParagraph
import goktmark.text.Reader
import goktmark.util.b
import goktmark.util.isBlank
import goktmark.util.isSpace

private val allowedBlockTags: Set<String> = setOf(
    "address", "article", "aside", "base", "basefont", "blockquote", "body", "caption", "center", "col", "colgroup", "dd",
    "details", "dialog", "dir", "div", "dl", "dt", "fieldset", "figcaption", "figure", "footer", "form", "frame", "frameset",
    "h1", "h2", "h3", "h4", "h5", "h6", "head", "header", "hr", "html", "iframe", "legend", "li", "link", "main", "menu",
    "menuitem", "meta", "nav", "noframes", "ol", "optgroup", "option", "p", "param", "search", "section", "summary", "table",
    "tbody", "td", "tfoot", "th", "thead", "title", "tr", "track", "ul",
)

private val htmlBlockType2Close = "-->".toByteArray()
private val htmlBlockType3Close = "?>".toByteArray()
private val htmlBlockType4Close = ">".toByteArray()
private val htmlBlockType5Close = "]]>".toByteArray()

private val COMMENT_OPEN = "<!--".toByteArray()
private val PI_OPEN = "<?".toByteArray()
private val DECLARATION_OPEN = "<!".toByteArray()
private val CDATA_OPEN = "<![CDATA[".toByteArray()

/** The number of leading spaces; upstream's second result is `i <= 3`. */
private fun countLeadingSpaces(line: ByteArray): Int {
    var i = 0
    while (i < line.size && line[i] == ' '.b) {
        i++
    }
    return i
}

private fun scanHTMLBlockOpen1(line: ByteArray): Boolean {
    val i = countLeadingSpaces(line)
    if (i > 3 || i >= line.size || line[i] != '<'.b) return false
    val rest = i + 1
    val n = when {
        hasPrefixFoldAt(line, rest, "textarea") -> "textarea".length
        hasPrefixFoldAt(line, rest, "script") -> "script".length
        hasPrefixFoldAt(line, rest, "style") -> "style".length
        hasPrefixFoldAt(line, rest, "pre") -> "pre".length
        else -> return false
    }
    val after = rest + n
    if (after == line.size) return true
    val c = line[after]
    return isSpace(c) || c == '>'.b
}

private fun scanHTMLBlockClose1(line: ByteArray): Boolean =
    containsFold(line, "</script>") || containsFold(line, "</pre>") || containsFold(line, "</style>") || containsFold(line, "</textarea>")

private fun scanHTMLBlockOpen2(line: ByteArray): Boolean {
    val i = countLeadingSpaces(line)
    return i <= 3 && hasPrefix(line.view(i), COMMENT_OPEN)
}

private fun scanHTMLBlockOpen3(line: ByteArray): Boolean {
    val i = countLeadingSpaces(line)
    return i <= 3 && hasPrefix(line.view(i), PI_OPEN)
}

private fun scanHTMLBlockOpen4(line: ByteArray): Boolean {
    var i = countLeadingSpaces(line)
    if (i > 3 || !hasPrefix(line.view(i), DECLARATION_OPEN)) return false
    i += 2
    return i < line.size && (line[i] >= 'A'.b && line[i] <= 'Z'.b || line[i] >= 'a'.b && line[i] <= 'z'.b)
}

private fun scanHTMLBlockOpen5(line: ByteArray): Boolean {
    val i = countLeadingSpaces(line)
    return i <= 3 && hasPrefix(line.view(i), CDATA_OPEN)
}

/** The tag name of a type 6 block start, or null (upstream: (tagName, ok)). */
private fun scanHTMLBlockOpen6(line: ByteArray): ByteArray? {
    var i = countLeadingSpaces(line)
    if (i > 3 || i >= line.size || line[i] != '<'.b) return null
    i++
    if (i < line.size && line[i] == '/'.b) {
        i++
        while (i < line.size && line[i] == ' '.b) {
            i++
        }
    }
    val start = i
    val end = scanTagNameBytes(line, i)
    if (end < 0) return null
    if (end < line.size) {
        val c = line[end]
        if (!isSpace(c) && c != '>'.b && (c != '/'.b || end + 1 >= line.size || line[end + 1] != '>'.b)) return null
    }
    return line.view(start, end)
}

/** A type 7 block start (upstream: (tagName, isCloseTag, hasAttr, ok) with ok true). */
private class HtmlOpen7(val tagName: ByteArray, val isCloseTag: Boolean, val hasAttr: Boolean)

/** Upstream's scanHTMLBlockOpen7; null where upstream's ok is false (the other results are then not used). */
private fun scanHTMLBlockOpen7(line: ByteArray): HtmlOpen7? {
    var i = countLeadingSpaces(line)
    if (i > 3 || i >= line.size || line[i] != '<'.b) return null
    i++
    var isCloseTag = false
    if (i < line.size && line[i] == '/'.b) {
        isCloseTag = true
        i++
        while (i < line.size && line[i] == ' '.b) {
            i++
        }
    }
    val start = i
    var end = scanTagNameBytes(line, i)
    if (end < 0) return null
    val tagName = line.view(start, end)
    val attrScan = HtmlAttrScan()
    end = scanHTMLAttributesBytes(line, end, attrScan)
    while (end < line.size && isSpace(line[end])) {
        end++
    }
    if (end >= line.size) return null
    when (line[end]) {
        '/'.b -> {
            if (isCloseTag) return null
            if (end + 1 >= line.size || line[end + 1] != '>'.b) return null
            end += 2
        }
        '>'.b -> end++
        else -> return null
    }
    while (end < line.size && isSpace(line[end])) {
        end++
    }
    if (end != line.size) return null
    return HtmlOpen7(tagName, isCloseTag, attrScan.hasAttr)
}

private class HTMLBlockParser : BlockParser {
    override fun trigger(): ByteArray = byteArrayOf('<'.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        var node: HTMLBlock? = null
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val last = pc.lastOpenedBlock()?.node

        if (scanHTMLBlockOpen1(line)) {
            node = HTMLBlock(HTMLBlockKind1)
        } else if (scanHTMLBlockOpen2(line)) {
            node = HTMLBlock(HTMLBlockKind2)
        } else if (scanHTMLBlockOpen3(line)) {
            node = HTMLBlock(HTMLBlockKind3)
        } else if (scanHTMLBlockOpen4(line)) {
            node = HTMLBlock(HTMLBlockKind4)
        } else if (scanHTMLBlockOpen5(line)) {
            node = HTMLBlock(HTMLBlockKind5)
        } else {
            val open7 = scanHTMLBlockOpen7(line)
            if (open7 != null) {
                val tagName = open7.tagName.toGoString().lowercase()
                val isCloseTag = open7.isCloseTag
                if (tagName in allowedBlockTags) {
                    node = HTMLBlock(HTMLBlockKind6)
                } else if ((isCloseTag || tagName != "script" && tagName != "style" && tagName != "pre" && tagName != "textarea") &&
                    !isParagraph(last) && (!isCloseTag || !open7.hasAttr)
                ) { // type 7 can not interrupt paragraph
                    node = HTMLBlock(HTMLBlockKind7)
                }
            }
        }
        if (node == null) {
            val tagName = scanHTMLBlockOpen6(line)
            if (tagName != null && tagName.toGoString().lowercase() in allowedBlockTags) {
                node = HTMLBlock(HTMLBlockKind6)
            }
        }
        if (node != null) {
            node.value.appendSegment(segment)
            reader.advanceToEOL()
            return node to NoChildren
        }
        return null
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        val htmlBlock = node as HTMLBlock
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES

        val closurePattern = when (htmlBlock.htmlBlockKind) {
            HTMLBlockKind2 -> htmlBlockType2Close
            HTMLBlockKind3 -> htmlBlockType3Close
            HTMLBlockKind4 -> htmlBlockType4Close
            HTMLBlockKind5 -> htmlBlockType5Close
            else -> null
        }
        when (htmlBlock.htmlBlockKind) {
            HTMLBlockKind1 -> {
                val segments = htmlBlock.value.segmentList()!!
                if (segments.size == 1) {
                    if (scanHTMLBlockClose1(segments.bytes(0, reader.source()))) return Close
                }
                if (scanHTMLBlockClose1(line)) {
                    htmlBlock.value.appendSegment(segment)
                    reader.advanceToEOL()
                    return Close
                }
            }
            HTMLBlockKind2, HTMLBlockKind3, HTMLBlockKind4, HTMLBlockKind5 -> {
                val segments = htmlBlock.value.segmentList()!!
                if (segments.size == 1) {
                    if (contains(segments.bytes(0, reader.source()), closurePattern!!)) return Close
                }
                if (contains(line, closurePattern!!)) {
                    htmlBlock.value.appendSegment(segment)
                    reader.advanceToEOL()
                    return Close
                }
            }
            HTMLBlockKind6, HTMLBlockKind7 -> {
                if (isBlank(line)) return Close
            }
        }
        htmlBlock.value.appendSegment(segment)
        reader.advanceToEOL()
        return Continue or NoChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        // nothing to do
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

private val defaultHTMLBlockParser: BlockParser = HTMLBlockParser()

/** NewHTMLBlockParser return a new BlockParser that can parse html blocks. */
fun newHTMLBlockParser(): BlockParser = defaultHTMLBlockParser
