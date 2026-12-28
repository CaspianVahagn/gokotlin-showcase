package goktmark.extension

import goktmark.parser.Config
import goktmark.parser.Extension
import goktmark.parser.Option

private class GFMParserExtension : Extension {
    override fun parserOptions(cfg: Config): List<Option> =
        listOf(newLinkifyParser(), newTableParser(), newStrikethroughParser(), newTaskListItemParser()).flatMap { it.parserOptions(cfg) }
}

/** NewGFMParser returns a new parser.Extension that provides GitHub Flavored Markdown parser functionalities. */
fun newGFMParser(): Extension = GFMParserExtension()

private class GFMHTMLRendererExtension : goktmark.renderer.html.Extension {
    override fun rendererOptions(c: goktmark.renderer.Config): List<goktmark.renderer.html.Option> =
        listOf(newTableHTMLRenderer(), newStrikethroughHTMLRenderer(), newTaskListItemHTMLRenderer()).flatMap { it.rendererOptions(c) }
}

/** NewGFMHTMLRenderer returns a new html.Extension that provides GitHub Flavored Markdown HTML renderer functionalities. */
fun newGFMHTMLRenderer(): goktmark.renderer.html.Extension = GFMHTMLRendererExtension()
