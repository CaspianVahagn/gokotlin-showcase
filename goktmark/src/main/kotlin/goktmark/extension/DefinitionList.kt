package goktmark.extension

import goktmark.ast.BlockNode
import goktmark.ast.Node
import goktmark.ast.Paragraph
import goktmark.ast.WalkContinue
import goktmark.ast.WalkStatus
import goktmark.extension.ast.DefinitionDescription
import goktmark.extension.ast.DefinitionList
import goktmark.extension.ast.DefinitionTerm
import goktmark.extension.ast.KindDefinitionDescription
import goktmark.extension.ast.KindDefinitionList
import goktmark.extension.ast.KindDefinitionTerm
import goktmark.parser.BlockParser
import goktmark.parser.Close
import goktmark.parser.Config
import goktmark.parser.Context
import goktmark.parser.Continue
import goktmark.parser.Extension
import goktmark.parser.HasChildren
import goktmark.parser.Option
import goktmark.parser.RequireParagraph
import goktmark.parser.State
import goktmark.parser.withBlockParsers
import goktmark.renderer.html.GlobalAttributeFilter
import goktmark.renderer.html.NodeRenderer
import goktmark.renderer.html.openTag
import goktmark.renderer.html.renderAttributes
import goktmark.renderer.html.withIsInTightBlockFunc
import goktmark.renderer.html.withNodeRenderers
import goktmark.text.Reader
import goktmark.util.BufWriter
import goktmark.util.BytesFilter
import goktmark.util.PrioritizedValue
import goktmark.util.b
import goktmark.util.indentPosition
import goktmark.util.indentWidth
import goktmark.util.isBlank

private class DefinitionListParser : BlockParser {
    override fun trigger(): ByteArray = byteArrayOf(':'.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        if (parent is DefinitionList) return null
        val (line, _) = reader.peekLine()
        if (line == null) return null
        val pos = pc.blockOffset()
        val indent = pc.blockIndent()
        if (pos < 0 || line[pos] != ':'.b || indent != 0) return null

        val last = parent.lastChild
        // need 1 or more spaces after ':'
        var (w, _) = indentWidth(line.view(pos + 1), pos + 1)
        if (w < 1) return null
        if (w >= 8) { // starts with indented code
            w = 5
        }
        w += pos + 1 // 1 = ':'

        val list: DefinitionList
        var status = HasChildren
        if (last is Paragraph) {
            val previous = last.previousSibling
            if (previous is DefinitionList) { // is not first item
                list = previous
                list.offset = w
                list.temporaryParagraph = last
            } else { // is first item
                list = DefinitionList()
                list.offset = w
                list.temporaryParagraph = last
                status = status or RequireParagraph
            }
        } else if (last is DefinitionList) { // multiple description
            list = last
            list.offset = w
            list.temporaryParagraph = null
        } else {
            return null
        }

        return Pair(list, status)
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        val (line, _) = reader.peekLine()
        if (line == null || isBlank(line)) return Continue or HasChildren
        val list = node as DefinitionList
        val (w, _) = indentWidth(line, reader.lineOffset())
        if (w < list.offset) return Close
        val (pos, padding) = indentPosition(line, reader.lineOffset(), list.offset)
        reader.advanceAndSetPadding(pos, padding)
        return Continue or HasChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        // nothing to do
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

private val defaultDefinitionListParser: BlockParser = DefinitionListParser()

class DefinitionListParserConfig {
    internal var attribute = false
    internal var parserConfig: Config? = null

    // Not named `attribute`: the internal property and function of this public class are both exported in Go and would share one name.
    internal fun useAttribute(): Boolean = attribute || parserConfig?.attribute == true
}

/** DefinitionListParserOption is a functional option for the definition list parser extension. */
fun interface DefinitionListParserOption {
    fun applyDefinitionListParserOption(c: DefinitionListParserConfig)
}

private class DefinitionDescriptionParser(private val config: DefinitionListParserConfig) : BlockParser {
    override fun trigger(): ByteArray = byteArrayOf(':'.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val (line, _) = reader.peekLine()
        if (line == null) return null
        val pos = pc.blockOffset()
        val indent = pc.blockIndent()
        if (pos < 0 || line[pos] != ':'.b || indent != 0) return null
        val list = parent as? DefinitionList ?: return null
        val para = list.temporaryParagraph
        list.temporaryParagraph = null
        if (para != null) {
            val l = para.sourceLen()
            for (i in 0 until l) {
                val term = DefinitionTerm()
                term.appendSource(para.sourceAt(i).trimRightSpace(reader.source()))
                if (config.useAttribute()) {
                    parseLastLineAttributes(term, reader)
                }
                list.appendChild(term)
            }
            para.parent!!.removeChild(para)
        }
        val (cpos, padding) = indentPosition(line.view(pos + 1), pos + 1, list.offset - pos - 1)
        reader.advanceAndSetPadding(cpos + 1, padding)

        return Pair(DefinitionDescription(), HasChildren)
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        // definitionListParser detects end of the description.
        // so this method will never be called.
        return Continue or HasChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        val desc = node as DefinitionDescription
        desc.isTight = !desc.hasBlankPreviousLines()
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

private class DefinitionListHTMLRendererExtension : goktmark.renderer.html.Extension {
    override fun rendererOptions(c: goktmark.renderer.Config): List<goktmark.renderer.html.Option> = listOf(
        withNodeRenderers(
            mapOf(
                KindDefinitionList to NodeRenderer(::renderDefinitionList),
                KindDefinitionTerm to NodeRenderer(::renderDefinitionTerm),
                KindDefinitionDescription to NodeRenderer(::renderDefinitionDescription),
            ),
        ),
        withIsInTightBlockFunc(::definitionListIsInTightBlock),
    )

    private fun renderDefinitionList(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (entering) {
            w.openTag("dl", n, DefinitionListAttributeFilter, source, rc, "\n")
        } else {
            w.writeString("</dl>\n")
        }
        return WalkContinue
    }

    private fun renderDefinitionTerm(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (entering) {
            w.openTag("dt", n, DefinitionTermAttributeFilter, source, rc)
        } else {
            w.writeString("</dt>\n")
        }
        return WalkContinue
    }

    private fun renderDefinitionDescription(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (entering) {
            val n = node as DefinitionDescription
            w.writeString("<dd")
            if (n.attributes() != null) {
                renderAttributes(w, source, n, DefinitionDescriptionAttributeFilter, rc)
            }
            w.writeString(if (n.isTight) ">" else ">\n")
        } else {
            w.writeString("</dd>\n")
        }
        return WalkContinue
    }
}

/** NewDefinitionListHTMLRenderer returns a new html.Extension for rendering DefinitionList nodes. */
fun newDefinitionListHTMLRenderer(): goktmark.renderer.html.Extension = DefinitionListHTMLRendererExtension()

/** DefinitionListAttributeFilter defines attribute names which dl elements can have. */
val DefinitionListAttributeFilter: BytesFilter = GlobalAttributeFilter

/** DefinitionTermAttributeFilter defines attribute names which dt elements can have. */
val DefinitionTermAttributeFilter: BytesFilter = GlobalAttributeFilter

/** DefinitionDescriptionAttributeFilter defines attribute names which dd elements can have. */
val DefinitionDescriptionAttributeFilter: BytesFilter = GlobalAttributeFilter

private class DefinitionListParserExtension(private val config: DefinitionListParserConfig) : Extension {
    override fun parserOptions(cfg: Config): List<Option> {
        config.parserConfig = cfg
        return listOf(
            withBlockParsers(
                PrioritizedValue(defaultDefinitionListParser, 101),
                PrioritizedValue(DefinitionDescriptionParser(config), 102),
            ),
        )
    }
}

/**
 * NewDefinitionListParser returns a new parser.Extension for parsing PHP Markdown Extra Definition lists.
 *
 * If parser.WithAttribute is enabled in the parser or [withAttribute] is passed to this function, a trailing attribute block such as
 * `Term {#term-id .cls}` is parsed as attributes of the definition term.
 */
fun newDefinitionListParser(vararg opts: DefinitionListParserOption): Extension =
    DefinitionListParserExtension(DefinitionListParserConfig().apply { opts.forEach { it.applyDefinitionListParserOption(this) } })

private fun definitionListIsInTightBlock(n: Node): Boolean {
    val desc = n.parent as? DefinitionDescription ?: return false
    val b = n as? BlockNode
    return desc.isTight && (b == null || !b.hasBlankPreviousLines())
}
