package goktmark.extension

import goktmark.ast.Node
import goktmark.ast.WalkContinue
import goktmark.ast.WalkStatus
import goktmark.extension.ast.KindStrikethrough
import goktmark.extension.ast.Strikethrough
import goktmark.parser.Config
import goktmark.parser.Context
import goktmark.parser.Delimiter
import goktmark.parser.DelimiterProcessor
import goktmark.parser.Extension
import goktmark.parser.InlineParser
import goktmark.parser.Option
import goktmark.parser.ParseDelimiterFunc
import goktmark.parser.parseDelimiter
import goktmark.parser.withInlineParsers
import goktmark.renderer.html.GlobalAttributeFilter
import goktmark.renderer.html.NodeRenderer
import goktmark.renderer.html.openTag
import goktmark.renderer.html.withNodeRenderers
import goktmark.text.Reader
import goktmark.util.BufWriter
import goktmark.util.BytesFilter
import goktmark.util.b
import goktmark.util.PrioritizedValue

private class StrikethroughDelimiterProcessor : DelimiterProcessor {
    override fun isDelimiter(b: Byte): Boolean = b == '~'.b

    override fun canOpenCloser(opener: Delimiter, closer: Delimiter): Boolean = opener.char == closer.char

    override fun onMatch(consumes: Int): Node = Strikethrough()
}

private val defaultStrikethroughDelimiterProcessor: DelimiterProcessor = StrikethroughDelimiterProcessor()

class StrikethroughParserConfig {
    internal var f: ParseDelimiterFunc = ::parseDelimiter
}

/** StrikethroughParserOption is an option for strikethrough extension. */
typealias StrikethroughParserOption = (StrikethroughParserConfig) -> Unit

/** WithParseDelimiterFunc sets a custom ParseDelimiterFunc for strikethrough extension. */
fun withParseDelimiterFunc(f: ParseDelimiterFunc): StrikethroughParserOption = { c -> c.f = f }

/**
 * Upstream keeps the configured function but parses with parser.ParseDelimiter (and its CloseBlock has a signature that is no
 * parser.CloseBlocker); both are kept.
 */
private class StrikethroughParser(private val f: ParseDelimiterFunc) : InlineParser {
    override fun trigger(): ByteArray = byteArrayOf('~'.b)

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        val before = block.precedingCharacter()
        if (before == '~') return null
        val (line, _) = block.peekLine()
        if (line == null) return null
        var n = 0
        while (n < line.size && line[n] == '~'.b) {
            n++
        }
        if (n > 2) return null
        return parseDelimiter(block, 1, defaultStrikethroughDelimiterProcessor, pc)
    }
}

private fun newStrikethroughInlineParser(opts: List<StrikethroughParserOption>): InlineParser =
    StrikethroughParser(StrikethroughParserConfig().apply { opts.forEach { it(this) } }.f)

private class StrikethroughHTMLRendererExtension : goktmark.renderer.html.Extension {
    override fun rendererOptions(c: goktmark.renderer.Config): List<goktmark.renderer.html.Option> = listOf(
        withNodeRenderers(
            mapOf(KindStrikethrough to NodeRenderer(::renderStrikethrough)),
        ),
    )

    private fun renderStrikethrough(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (entering) {
            w.openTag("del", n, StrikethroughAttributeFilter, source, rc)
        } else {
            w.writeString("</del>")
        }
        return WalkContinue
    }
}

/** NewStrikethroughHTMLRenderer returns a new html.Extension for rendering Strikethrough nodes. */
fun newStrikethroughHTMLRenderer(): goktmark.renderer.html.Extension = StrikethroughHTMLRendererExtension()

/** StrikethroughAttributeFilter defines attribute names which del elements can have. */
val StrikethroughAttributeFilter: BytesFilter = GlobalAttributeFilter

private class StrikethroughParserExtension(private val opts: Array<out StrikethroughParserOption>) : Extension {
    override fun parserOptions(cfg: Config): List<Option> {
        val opts = buildList {
            addAll(opts)
            cfg.parseDelimiterFunc?.let { add(withParseDelimiterFunc(it)) }
        }
        return listOf(withInlineParsers(PrioritizedValue(newStrikethroughInlineParser(opts), 500)))
    }
}

/** NewStrikethroughParser returns a new parser.Extension for parsing strikethrough expressions. */
fun newStrikethroughParser(vararg opts: StrikethroughParserOption): Extension = StrikethroughParserExtension(opts)
