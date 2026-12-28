package goktmark.parser

import goktmark.ast.Emphasis
import goktmark.ast.Node
import goktmark.ast.Strong
import goktmark.text.Reader
import goktmark.util.b

private class EmphasisDelimiterProcessor : DelimiterProcessor {
    override fun isDelimiter(b: Byte): Boolean = b == '*'.b || b == '_'.b

    override fun canOpenCloser(opener: Delimiter, closer: Delimiter): Boolean = opener.char == closer.char

    override fun onMatch(consumes: Int): Node = if (consumes == 1) Emphasis() else Strong()
}

private val defaultEmphasisDelimiterProcessor: DelimiterProcessor = EmphasisDelimiterProcessor()

/** EmphasisConfig struct is a data structure that holds configuration of the parsers related to emphasis. */
class EmphasisConfig {
    internal var f: ParseDelimiterFunc = ::parseDelimiter
}

/** A EmphasisOption interface sets options for emphasis parsers. */
interface EmphasisOption {
    fun setEmphasisOption(p: EmphasisConfig)
}

private class EmphasisParser(private val f: ParseDelimiterFunc) : InlineParser {
    override fun trigger(): ByteArray = byteArrayOf('*'.b, '_'.b)

    override fun parse(parent: Node, block: Reader, pc: Context): Node? = f(block, 1, defaultEmphasisDelimiterProcessor, pc)
}

/** NewEmphasisParser return a new InlineParser that parses emphasises. */
fun newEmphasisParser(vararg opts: EmphasisOption): InlineParser {
    val config = EmphasisConfig()
    for (o in opts) {
        o.setEmphasisOption(config)
    }
    return EmphasisParser(config.f)
}
