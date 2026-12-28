// Package html implements renderer that outputs HTMLs.
package goktmark.renderer.html

import go.unicode.utf8.encodeRune
import goktmark.ast.AutoLink
import goktmark.ast.CodeBlock
import goktmark.ast.CodeSpan
import goktmark.ast.HTMLBlock
import goktmark.ast.Heading
import goktmark.ast.Image
import goktmark.ast.InlineNode
import goktmark.ast.KindAutoLink
import goktmark.ast.KindBlockquote
import goktmark.ast.KindCodeBlock
import goktmark.ast.KindCodeSpan
import goktmark.ast.KindDocument
import goktmark.ast.KindEmphasis
import goktmark.ast.KindHTMLBlock
import goktmark.ast.KindHeading
import goktmark.ast.KindImage
import goktmark.ast.KindLink
import goktmark.ast.KindLinkReferenceDefinition
import goktmark.ast.KindList
import goktmark.ast.KindListItem
import goktmark.ast.KindParagraph
import goktmark.ast.KindRawHTML
import goktmark.ast.KindStrong
import goktmark.ast.KindText
import goktmark.ast.KindThematicBreak
import goktmark.ast.Link
import goktmark.ast.ListBlock
import goktmark.ast.Node
import goktmark.ast.NodeKind
import goktmark.ast.Paragraph
import goktmark.ast.RawHTML
import goktmark.ast.Text
import goktmark.ast.WalkContinue
import goktmark.ast.WalkSkipChildren
import goktmark.ast.WalkStatus
import goktmark.renderer.Context
import goktmark.renderer.Helper
import goktmark.renderer.RenderOption
import goktmark.renderer.Renderer
import goktmark.renderer.newContextKey
import goktmark.util.BufWriter
import goktmark.util.BytesFilter
import goktmark.util.eastAsianWidth
import goktmark.util.b
import goktmark.util.escapeHTMLByte
import goktmark.util.indexByte
import goktmark.util.isEastAsianWideRune
import goktmark.util.isSpace
import goktmark.util.isSpaceDiscardingUnicodeRune
import goktmark.util.newBufWriter
import goktmark.util.newBufWriterSize
import goktmark.util.newBytesFilterString
import goktmark.util.stringToReadOnlyBytes
import goktmark.util.toRune
import goktmark.util.u
import goktmark.util.urlEscape

/** NodeRenderer is a renderer that renders AST nodes as (X)HTML (upstream's NodeRendererFunc is a lambda `NodeRenderer { w, source, n, entering, rc -> ... }`). */
typealias NodeRenderer = goktmark.renderer.NodeRenderer

/** NodeRendererDecorator is a decorator that decorates NodeRenderer. */
typealias NodeRendererDecorator = goktmark.renderer.NodeRendererDecorator

/** Extension is an extension that extends HTML based renderers. */
typealias Extension = goktmark.renderer.Extension

/** Option is a functional option for HTML based renderers. */
typealias Option = goktmark.renderer.Option

/** WithNodeRenderers sets a node renderer for the given node kind. */
fun withNodeRenderers(nodeRenderers: Map<NodeKind, NodeRenderer>): Option = goktmark.renderer.withNodeRenderers(nodeRenderers)

/** WithNodeRenderer sets a node renderer for the given node kind. */
fun withNodeRenderer(kind: NodeKind, nodeRenderer: NodeRenderer): Option = goktmark.renderer.withNodeRenderer(kind, nodeRenderer)

/** WithNodeRendererDecorators sets a node renderer decorator for the given node kind; a decorator already set for a kind is applied to the new one's result. */
fun withNodeRendererDecorators(decorators: Map<NodeKind, NodeRendererDecorator>): Option =
    goktmark.renderer.withNodeRendererDecorators(decorators)

/** WithNodeRendererDecorator sets a node renderer decorator for the given node kind. */
fun withNodeRendererDecorator(kind: NodeKind, decorator: NodeRendererDecorator): Option =
    goktmark.renderer.withNodeRendererDecorator(kind, decorator)

/** IsInTightBlockFunc determines whether a paragraph node is inside a tight block and should be rendered without <p> tags. */
typealias IsInTightBlockFunc = (n: Node) -> Boolean

/** IsInTightBlock returns true if the paragraph is a direct child of a ListItem whose parent List is tight. */
fun isInTightBlock(n: Node): Boolean {
    val parent = n.parent ?: return false
    val gp = parent.parent ?: return false
    if (gp is ListBlock) return gp.isTight
    return false
}

/** A ParagraphConfig struct has configurations for paragraph rendering. */
class ParagraphConfig {
    /** IsInTightBlockFunc determines whether a paragraph should be rendered without <p> tags because it is inside a tight block. */
    var isInTightBlockFunc: IsInTightBlockFunc? = ::isInTightBlock
}

/** A Config struct has configurations for the HTML based renderers (upstream's Default() values are the initial ones). */
class Config : goktmark.renderer.Config() {
    var hardWraps = false
    var lineBreakStrategy: LineBreakStrategy? = null
    var xhtml = false
    var unsafe = false
    var paragraph = ParagraphConfig()

    /** `thisConfig := *cfg`. */
    internal fun copy(): Config {
        val c = Config()
        copyRendererConfigTo(c)
        c.hardWraps = hardWraps
        c.lineBreakStrategy = lineBreakStrategy
        c.xhtml = xhtml
        c.unsafe = unsafe
        c.paragraph = ParagraphConfig()
        c.paragraph.isInTightBlockFunc = paragraph.isInTightBlockFunc
        return c
    }
}

/** An option that changes the HTML configuration (upstream: renderer.NewOptionFunc(func(c *Config))). */
private inline fun htmlOption(crossinline f: (Config) -> Unit): Option = Option { c -> f(c as Config) }

/** WithHardWraps is a functional option that indicates whether softline breaks should be rendered as '<br>'. */
fun withHardWraps(): Option = htmlOption { c -> c.hardWraps = true }

/** LineBreakStrategy is an interface that defines a strategy for determining whether a line break should be rendered as a new line. */
interface LineBreakStrategy {
    /** SoftLineBreak returns true if a soft line break should be rendered as a new line. */
    fun softLineBreak(thisLastRune: Char, siblingFirstRune: Char): Boolean
}

/** WithLineBreakStrategy is a functional option that sets a custom line break strategy. */
fun withLineBreakStrategy(strategy: LineBreakStrategy): Option = htmlOption { c -> c.lineBreakStrategy = strategy }

private class SimpleEastAsianLineBreakStrategyImpl : LineBreakStrategy {
    override fun softLineBreak(thisLastRune: Char, siblingFirstRune: Char): Boolean =
        !isEastAsianWideRune(thisLastRune) || !isEastAsianWideRune(siblingFirstRune)
}

/** SimpleEastAsianLineBreakStrategy follows east_asian_line_breaks in Pandoc. */
val SimpleEastAsianLineBreakStrategy: LineBreakStrategy = SimpleEastAsianLineBreakStrategyImpl()

private class CSSText3LineBreakStrategyImpl : LineBreakStrategy {
    override fun softLineBreak(thisLastRune: Char, siblingFirstRune: Char): Boolean {
        // Implements CSS text level3 Segment Break Transformation Rules with some enhancements.
        // References:
        //   - https://www.w3.org/TR/2020/WD-css-text-3-20200429/#line-break-transform
        //   - https://github.com/w3c/csswg-drafts/issues/5086

        // Rule1:
        //   If the character immediately before or immediately after the segment break is
        //   the zero-width space character (U+200B), then the break is removed, leaving behind the zero-width space.
        if (thisLastRune == '​' || siblingFirstRune == '​') return false

        // Rule2:
        //   Otherwise, if the East Asian Width property of both the character before and after the segment break is
        //   F, W, or H (not A), and neither side is Hangul, then the segment break is removed.
        val thisWidth = eastAsianWidth(thisLastRune)
        val siblingWidth = eastAsianWidth(siblingFirstRune)
        if ((thisWidth == "F" || thisWidth == "W" || thisWidth == "H") &&
            (siblingWidth == "F" || siblingWidth == "W" || siblingWidth == "H")
        ) {
            return go.unicode.`is`(go.unicode.hangul, thisLastRune) || go.unicode.`is`(go.unicode.hangul, siblingFirstRune)
        }

        // Rule3:
        //   Otherwise, if either the character before or after the segment break belongs to
        //   the space-discarding character set or is U+3000, then the segment break is removed.
        if (isSpaceDiscardingUnicodeRune(thisLastRune) || thisLastRune == '　' ||
            isSpaceDiscardingUnicodeRune(siblingFirstRune) || siblingFirstRune == '　'
        ) {
            return false
        }

        // Rule4:
        //   Otherwise, the segment break is converted to a space (U+0020).
        return true
    }
}

/** CSSText3LineBreakStrategy follows CSS Text Module Level 3 with some enhancements for CJK. */
val CSSText3LineBreakStrategy: LineBreakStrategy = CSSText3LineBreakStrategyImpl()

/** WithXHTML is a functional option indicates that nodes should be rendered in xhtml instead of HTML5. */
fun withXHTML(): Option = htmlOption { c -> c.xhtml = true }

/** WithUnsafe is a functional option that renders dangerous contents (raw htmls and potentially dangerous links) as it is. */
fun withUnsafe(): Option = htmlOption { c -> c.unsafe = true }

/**
 * WithIsInTightBlockFunc is a functional option that adds a custom function to determine whether a paragraph node is inside a
 * tight block and should be rendered without <p> tags. A paragraph is tight if any registered function returns true.
 */
fun withIsInTightBlockFunc(fn: IsInTightBlockFunc): Option = htmlOption { c ->
    val prev = c.paragraph.isInTightBlockFunc
    if (prev == null) {
        c.paragraph.isInTightBlockFunc = fn
    } else {
        c.paragraph.isInTightBlockFunc = { n -> prev(n) || fn(n) }
    }
}

/** WithExtensions adds extensions. */
fun withExtensions(vararg extensions: Extension): Option = goktmark.renderer.withExtensions(*extensions)

private val htmlWriterKey = newContextKey()
private val textWriterKey = newContextKey()
private val linkURLWriterKey = newContextKey()

private const val MAX_RENDER_BUFFER_SIZE = 64 * 1024

private class HTMLRenderer(private val helper: Helper) : Renderer {
    override fun render(w: go.io.Writer, source: ByteArray, n: Node, vararg opts: RenderOption) {
        if (w is BufWriter) {
            helper.render(w, source, n, *opts)
            return
        }
        val size = minOf(source.size * 3, MAX_RENDER_BUFFER_SIZE)
        helper.render(newBufWriterSize(w, size), source, n, *opts)
    }

    override fun renderStringSource(w: go.io.Writer, source: String, n: Node, vararg opts: RenderOption) {
        render(w, stringToReadOnlyBytes(source), n, *opts)
    }
}

/** New (upstream `html.New`) returns a new Renderer with given options. */
fun newRenderer(vararg opts: Option): Renderer {
    val all = ArrayList<Option>()
    all.add(withExtensions(newCommonMark()))
    for (o in opts) {
        all.add(o)
    }
    val helper = Helper(Config(), all) { w, _, _, rc ->
        rc.set(htmlWriterKey, HTMLWriter(w))
        rc.set(textWriterKey, TextWriter(w))
        rc.set(linkURLWriterKey, LinkURLWriter(w))
    }
    return HTMLRenderer(helper)
}

/** ContextHTMLWriter returns a writer that writes HTML content. */
fun contextHTMLWriter(rc: Context): BufWriter =
    rc.get(htmlWriterKey) as? BufWriter ?: throw IllegalStateException("HTMLWriter not found in context")

/** ContextTextWriter returns a writer that writes text content. */
fun contextTextWriter(rc: Context): BufWriter =
    rc.get(textWriterKey) as? BufWriter ?: throw IllegalStateException("TextWriter not found in context")

/** ContextLinkURLWriter returns a writer that writes link URL content. */
fun contextLinkURLWriter(rc: Context): BufWriter =
    rc.get(linkURLWriterKey) as? BufWriter ?: throw IllegalStateException("LinkURLWriter not found in context")

private class CommonMarkHTML(private val opts: Array<out Option>) : Extension {
    private var config = Config()

    override fun rendererOptions(c: goktmark.renderer.Config): List<Option> {
        var cfg = c as Config
        if (opts.size != 0) {
            val thisConfig = cfg.copy()
            for (opt in opts) {
                opt.setFormatOption(thisConfig)
            }
            cfg = thisConfig
        }
        config = cfg
        val noop = NodeRenderer { _, _, _, _, _ -> WalkSkipChildren }

        return listOf(
            withNodeRenderers(
                mapOf(
                    KindDocument to NodeRenderer { _, _, _, _, _ -> WalkContinue },
                    KindHeading to NodeRenderer(::renderHeading),
                    KindBlockquote to NodeRenderer(::renderBlockquote),
                    KindCodeBlock to NodeRenderer(::renderCodeBlock),
                    KindHTMLBlock to NodeRenderer(::renderHTMLBlock),
                    KindList to NodeRenderer(::renderList),
                    KindListItem to NodeRenderer(::renderListItem),
                    KindParagraph to NodeRenderer(::renderParagraph),
                    KindThematicBreak to NodeRenderer(::renderThematicBreak),
                    KindLinkReferenceDefinition to noop,
                    KindAutoLink to NodeRenderer(::renderAutoLink),
                    KindCodeSpan to NodeRenderer(::renderCodeSpan),
                    KindEmphasis to NodeRenderer(::renderEmphasis),
                    KindStrong to NodeRenderer(::renderStrong),
                    KindImage to NodeRenderer(::renderImage),
                    KindLink to NodeRenderer(::renderLink),
                    KindRawHTML to NodeRenderer(::renderRawHTML),
                    KindText to NodeRenderer(::renderText),
                ),
            ),
        )
    }

    private fun renderHeading(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        val n = node as Heading
        if (entering) {
            w.writeString("<h")
            w.writeByte(LEVEL_DIGITS[n.level])
            if (n.attributes() != null) {
                renderAttributes(w, source, node, HeadingAttributeFilter, rc)
            }
            w.writeByte('>'.b)
        } else {
            w.writeString("</h")
            w.writeByte(LEVEL_DIGITS[n.level])
            w.writeString(">\n")
        }
        return WalkContinue
    }

    private fun renderBlockquote(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: Context): WalkStatus {
        if (entering) {
            if (n.attributes() != null) {
                w.writeString("<blockquote")
                renderAttributes(w, source, n, BlockquoteAttributeFilter, rc)
                w.writeByte('>'.b)
            } else {
                w.writeString("<blockquote>\n")
            }
        } else {
            w.writeString("</blockquote>\n")
        }
        return WalkContinue
    }

    private fun renderCodeBlock(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        val n = node as CodeBlock
        if (entering) {
            val tw = contextTextWriter(rc)
            w.writeString("<pre><code")
            val language = n.languageBytes(source)
            if (language != null) {
                w.writeString(" class=\"language-")
                tw.write(language)
                w.writeByte('"'.b)
            }
            w.writeByte('>'.b)
            n.value.writeTo(tw, source)
        } else {
            w.writeString("</code></pre>\n")
        }
        return WalkContinue
    }

    private fun renderHTMLBlock(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        val hw = contextHTMLWriter(rc)
        val n = node as HTMLBlock
        if (entering) {
            if (config.unsafe) {
                n.value.writeTo(hw, source)
            } else {
                w.writeString("<!-- raw HTML omitted -->\n")
            }
        }
        return WalkContinue
    }

    private fun renderList(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        val n = node as ListBlock
        val tag = if (n.isOrdered()) "ol" else "ul"
        if (entering) {
            w.writeByte('<'.b)
            w.writeString(tag)
            if (n.isOrdered() && n.start != 1) {
                w.writeString(" start=\"")
                w.writeString(n.start.toString())
                w.writeByte('"'.b)
            }
            if (n.attributes() != null) {
                renderAttributes(w, source, n, ListAttributeFilter, rc)
            }
            w.writeString(">\n")
        } else {
            w.writeString("</")
            w.writeString(tag)
            w.writeString(">\n")
        }
        return WalkContinue
    }

    private fun renderListItem(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: Context): WalkStatus {
        if (entering) {
            w.openTag("li", n, ListItemAttributeFilter, source, rc)
            val fc = n.firstChild
            if (fc != null && (fc !is Paragraph || !config.paragraph.isInTightBlockFunc!!(fc))) {
                w.writeByte('\n'.b)
            }
        } else {
            w.writeString("</li>\n")
        }
        return WalkContinue
    }

    private fun renderParagraph(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: Context): WalkStatus {
        if (config.paragraph.isInTightBlockFunc!!(n)) {
            if (!entering && n.nextSibling != null && n.firstChild != null) {
                w.writeByte('\n'.b)
            }
            return WalkContinue
        }
        if (entering) {
            w.openTag("p", n, ParagraphAttributeFilter, source, rc)
        } else {
            w.writeString("</p>\n")
        }
        return WalkContinue
    }

    private fun renderThematicBreak(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: Context): WalkStatus {
        if (!entering) return WalkContinue
        w.writeString("<hr")
        if (n.attributes() != null) {
            renderAttributes(w, source, n, ThematicAttributeFilter, rc)
        }
        w.writeString(if (config.xhtml) " />\n" else ">\n")
        return WalkContinue
    }

    private fun renderAutoLink(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        val n = node as AutoLink
        if (!entering) return WalkContinue
        val dest = n.destination.decoded(source)
        w.html {
            tag("a", {
                attr("href") {
                    if (config.unsafe || !isDangerousURLBytes(dest)) {
                        contextLinkURLWriter(rc).write(dest)
                    }
                }
                if (n.attributes() != null) {
                    renderAttributes(w, source, n, LinkAttributeFilter, rc)
                }
            }) {
                n.label.writeTo(contextTextWriter(rc), source)
            }
        }
        return WalkContinue
    }

    private fun renderCodeSpan(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: Context): WalkStatus {
        val tw = contextTextWriter(rc)
        if (entering) {
            w.openTag("code", n, CodeAttributeFilter, source, rc)
            (n as CodeSpan).value.writeTo(tw, source)
            return WalkSkipChildren
        }
        w.writeString("</code>")
        return WalkContinue
    }

    private fun renderEmphasis(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        if (entering) {
            w.openTag("em", node, EmphasisAttributeFilter, source, rc)
        } else {
            w.writeString("</em>")
        }
        return WalkContinue
    }

    private fun renderStrong(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        if (entering) {
            w.openTag("strong", node, StrongAttributeFilter, source, rc)
        } else {
            w.writeString("</strong>")
        }
        return WalkContinue
    }

    private fun renderLink(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        val n = node as Link
        if (entering) {
            w.writeString("<a href=\"")
            val dest = n.destination.decoded(source)
            if (config.unsafe || !isDangerousURLBytes(dest)) {
                contextLinkURLWriter(rc).write(dest)
            }
            w.writeByte('"'.b)
            if (!n.title.isEmpty()) {
                w.writeString(" title=\"")
                n.title.writeTo(contextTextWriter(rc), source)
                w.writeByte('"'.b)
            }
            if (n.attributes() != null) {
                renderAttributes(w, source, n, LinkAttributeFilter, rc)
            }
            w.writeByte('>'.b)
        } else {
            w.writeString("</a>")
        }
        return WalkContinue
    }

    private fun renderImage(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        if (!entering) return WalkContinue
        val n = node as Image
        val dest = n.destination.decoded(source)
        w.html {
            voidTag("img", config.xhtml) {
                attr("src") {
                    if (config.unsafe || !isDangerousURLBytes(dest)) {
                        contextLinkURLWriter(rc).write(dest)
                    }
                }
                attr("alt") { renderTexts(w, source, n, rc) }
                if (!n.title.isEmpty()) {
                    attr("title") { n.title.writeTo(contextTextWriter(rc), source) }
                }
                if (n.attributes() != null) {
                    renderAttributes(w, source, n, ImageAttributeFilter, rc)
                }
            }
        }
        return WalkSkipChildren
    }

    private fun renderRawHTML(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        if (!entering) return WalkSkipChildren
        if (config.unsafe) {
            val n = node as RawHTML
            val hw = contextHTMLWriter(rc)
            n.value.writeTo(hw, source)
            return WalkSkipChildren
        }
        w.writeString("<!-- raw HTML omitted -->")
        return WalkSkipChildren
    }

    private fun renderText(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: Context): WalkStatus {
        if (!entering) return WalkContinue
        val tw = contextTextWriter(rc)
        val n = node as Text
        val strategy = config.lineBreakStrategy
        if (n.hardLineBreak() || n.softLineBreak() && config.hardWraps) {
            n.value.writeTo(tw, source)
            w.writeString(if (config.xhtml) "<br />\n" else "<br>\n")
        } else if (n.softLineBreak()) {
            if (strategy != null) {
                val sv = n.value.value(source)
                tw.writeString(sv)

                var last = 0.toChar()
                // fast path: avoid double-decoding
                val b = stringToReadOnlyBytes(sv)
                var i = b.size - 1
                while (i >= 0 && isSpace(b[i])) {
                    i--
                }
                if (i >= 0) {
                    last = toRune(b, i)
                }
                // slow path
                if (last.code == 0) {
                    val (r, _) = lastRune(n, source)
                    last = r
                }

                // firstRune decodes only the first rune of the following nodes.
                val (first, _) = firstRune(n, source)
                if (strategy.softLineBreak(last, first)) {
                    w.writeByte('\n'.b)
                }
            } else {
                n.value.writeTo(tw, source)
                w.writeByte('\n'.b)
            }
        } else {
            n.value.writeTo(tw, source)
        }
        return WalkContinue
    }

    private fun renderTexts(w: BufWriter, source: ByteArray, n: Node, rc: Context) {
        var c = n.firstChild
        while (c != null) {
            if (c is Text) {
                renderText(w, source, c, true, rc)
            } else {
                renderTexts(w, source, c, rc)
            }
            c = c.nextSibling
        }
    }
}

private val LEVEL_DIGITS = "0123456".toByteArray()

/** NewCommonMark returns a new Extension that renders CommonMark compliant HTML. */
fun newCommonMark(vararg opts: Option): Extension = CommonMarkHTML(opts)

/** GlobalAttributeFilter defines attribute names which any elements can have. */
val GlobalAttributeFilter: BytesFilter = newBytesFilterString(
    "accesskey,autocapitalize,autofocus,class,contenteditable,dir,draggable,enterkeyhint,hidden,id,inert,inputmode,is,itemid," +
        "itemprop,itemref,itemscope,itemtype,lang,part,role,slot,spellcheck,style,tabindex,title,translate",
)

/** HeadingAttributeFilter defines attribute names which heading elements can have. */
val HeadingAttributeFilter: BytesFilter = GlobalAttributeFilter

/** BlockquoteAttributeFilter defines attribute names which blockquote elements can have. */
val BlockquoteAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString("cite")

/** ListAttributeFilter defines attribute names which list elements can have. */
val ListAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString("start,reversed,type")

/** ListItemAttributeFilter defines attribute names which list item elements can have. */
val ListItemAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString("value")

/** ParagraphAttributeFilter defines attribute names which paragraph elements can have. */
val ParagraphAttributeFilter: BytesFilter = GlobalAttributeFilter

/** ThematicAttributeFilter defines attribute names which hr elements can have. */
val ThematicAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString("align,color,noshade,size,width")

/** LinkAttributeFilter defines attribute names which link elements can have. */
val LinkAttributeFilter: BytesFilter =
    GlobalAttributeFilter.extendString("download,href,lang,media,ping,referrerpolicy,rel,shape,target")

/** CodeAttributeFilter defines attribute names which code elements can have. */
val CodeAttributeFilter: BytesFilter = GlobalAttributeFilter

/** EmphasisAttributeFilter defines attribute names which emphasis elements can have. */
val EmphasisAttributeFilter: BytesFilter = GlobalAttributeFilter

/** StrongAttributeFilter defines attribute names which strong elements can have. */
val StrongAttributeFilter: BytesFilter = GlobalAttributeFilter

/** ImageAttributeFilter defines attribute names which image elements can have. */
val ImageAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString(
    "align,border,crossorigin,decoding,height,importance,intrinsicsize,ismap,loading,referrerpolicy,sizes,srcset,usemap,width",
)

/** maxRuneScan bounds the number of nodes visited while looking for a rune. */
private const val MAX_RUNE_SCAN = 16

/** A budget shared by the recursion of [nodeRune] (upstream passes an *int). */
private class RuneBudget(var left: Int)

/** firstRune returns the first rune rendered after n. */
private fun firstRune(n: Node, source: ByteArray): Pair<Char, Boolean> = adjacentRune(n, source, true)

/** lastRune returns the last rune rendered up to and including n. */
private fun lastRune(n: Node, source: ByteArray): Pair<Char, Boolean> {
    val budget = RuneBudget(MAX_RUNE_SCAN)
    val (r, ok) = nodeRune(n, source, false, budget)
    if (ok) return r to true
    return adjacentRune(n, source, false)
}


/**
 * adjacentRune searches the inline nodes following n (forward) or preceding n (backward) for a visible rune. If n is the last
 * (first) child of an inline container, the search continues with the siblings of that container.
 */
private fun adjacentRune(n: Node, source: ByteArray, forward: Boolean): Pair<Char, Boolean> {
    val budget = RuneBudget(MAX_RUNE_SCAN)
    var node: Node? = n
    while (true) {
        var sib = sibling(node!!, forward)
        while (sib != null) {
            if (sib !is InlineNode) return '\u0000' to false
            budget.left--
            if (budget.left <= 0) return '\u0000' to false
            val (r, ok) = nodeRune(sib, source, forward, budget)
            if (ok) return r to true
            sib = sibling(sib, forward)
        }
        node = node.parent
        if (node !is InlineNode) return '\u0000' to false
    }
}

private fun sibling(n: Node, forward: Boolean): Node? = if (forward) n.nextSibling else n.previousSibling

private fun nodeRune(n: Node, source: ByteArray, forward: Boolean, budget: RuneBudget): Pair<Char, Boolean> {
    if (n is InlineNode) {
        if (forward) return n.firstRune(source)
        return n.lastRune(source)
    }
    var child = if (forward) n.firstChild else n.lastChild
    while (child != null && budget.left > 0) {
        budget.left--
        val (r, ok) = nodeRune(child, source, forward, budget)
        if (ok) return r to true
        child = sibling(child, forward)
    }
    return '\u0000' to false
}

/** RenderAttributes renders the attributes of the given node to the given writer. */
fun renderAttributes(writer: go.io.Writer, source: ByteArray, node: Node, filter: BytesFilter?, rc: Context?) {
    val w = writer as? BufWriter ?: newBufWriter(writer)
    val tw = TextWriter(w)
    val attrs = node.attributes() ?: return
    for (attr in attrs) {
        if (filter != null && !filter.containsString(attr.name)) {
            if (!attr.name.startsWith("data-")) continue
        }
        w.writeString(" ")
        w.writeString(attr.name)
        w.writeString("=\"")
        attr.value.writeTo(tw, source)
        w.writeByte('"'.b)
    }
}

/**
 * Writes the start tag of [name] (goktmark's helper; upstream spells it out in every renderer): `<name>` followed by [end] when [n]
 * has no attributes, else `<name`, the attributes that [filter] lets through (as [renderAttributes]) and `>` + [end]. Inline with
 * literal arguments, `"<$name>$end"` is one Go string constant: the common case is one write, as upstream's `WriteString("<p>")`.
 */
@Suppress("NOTHING_TO_INLINE")
inline fun BufWriter.openTag(name: String, n: Node, filter: BytesFilter, source: ByteArray, rc: Context, end: String = "") {
    if (n.attributes() != null) {
        writeString("<$name")
        renderAttributes(this, source, n, filter, rc)
        writeString(">$end")
    } else {
        writeString("<$name>$end")
    }
}

/**
 * The receiver of [html], a small DSL for the renderers that write a whole element in one call: `tag(name, attrs) { body }`,
 * `attr(name) { value }` and `+"text"` (a string or bytes written as they are). A value class over the writer with inline members,
 * so that it compiles to the same plain `w.WriteString(...)` calls as the hand-written sequence.
 * The class is not named `Html`: it would share a Go name with the function `html`.
 */
value class HtmlScope(val w: BufWriter) {
    /** Writes [this] string as it is. */
    @Suppress("NOTHING_TO_INLINE")
    inline operator fun String.unaryPlus() {
        w.writeString(this)
    }

    /** Writes [this] as it is. */
    @Suppress("NOTHING_TO_INLINE")
    inline operator fun ByteArray.unaryPlus() {
        w.write(this)
    }

    /** Writes ` name="`, [value] and `"`. */
    inline fun attr(name: String, value: HtmlScope.() -> Unit) {
        w.writeString(" $name=\"")
        value()
        w.writeString("\"")
    }

    /** Writes `<name`, [attrs], `>`, [body] and `</name>`. */
    inline fun tag(name: String, attrs: HtmlScope.() -> Unit, body: HtmlScope.() -> Unit) {
        w.writeString("<$name")
        attrs()
        w.writeString(">")
        body()
        w.writeString("</$name>")
    }

    /** Writes `<name`, [attrs] and ` />` (XHTML) or `>`: an element without content. */
    inline fun voidTag(name: String, xhtml: Boolean, attrs: HtmlScope.() -> Unit) {
        w.writeString("<$name")
        attrs()
        w.writeString(if (xhtml) " />" else ">")
    }
}

/** Runs [block] with the DSL over this writer: `w.html { tag("p", {}) { +"text" } }`. */
inline fun BufWriter.html(block: HtmlScope.() -> Unit) {
    HtmlScope(this).block()
}

private val replacementCharacter = "�".toByteArray()

/** Writes HTML as it is, except a NUL byte, which becomes U+FFFD. */
private class HTMLWriter(private val w: BufWriter) : BufWriter {
    override fun write(p: ByteArray): Int {
        var consumed = 0
        var rest = p
        while (rest.size > 0) {
            val i = indexByte(rest, 0, 0)
            if (i < 0) return consumed + w.write(rest)
            if (i > 0) {
                w.write(rest.view(0, i))
                consumed += i
            }
            w.write(replacementCharacter)
            consumed++
            rest = rest.view(i + 1)
        }
        return consumed
    }

    override fun writeByte(c: Byte) {
        if (c == 0.toByte()) w.write(replacementCharacter) else w.writeByte(c)
    }

    override fun writeRune(r: Char): Int {
        val rbuf = ByteArray(4)
        val n = encodeRune(rbuf, r)
        return write(rbuf.view(0, n))
    }

    override fun writeString(s: String): Int = write(stringToReadOnlyBytes(s))

    override fun flush() {
        w.flush()
    }
}

private val htmlEscapedBytes = byteArrayOf(0, '"'.b, '&'.b, '<'.b, '>'.b)

/** `len(htmlEscapedBytes)` as a constant, so that the positions array has a constant size (Go keeps it on the stack). */
private const val HTML_ESCAPED_BYTE_COUNT = 5

private const val TEXT_WRITER_JUMP_THRESHOLD = 32

/** Writes text with the HTML special characters escaped. */
private class TextWriter(private val w: BufWriter) : BufWriter {
    override fun write(p: ByteArray): Int {
        val l = p.size
        if (l < TEXT_WRITER_JUMP_THRESHOLD) return writeShort(p)
        val positions = IntArray(HTML_ESCAPED_BYTE_COUNT)
        var found = false
        for (k in 0 until htmlEscapedBytes.size) {
            positions[k] = indexByte(p, 0, htmlEscapedBytes[k])
            found = found || positions[k] != -1
        }
        if (!found) return w.write(p)
        var n = 0
        while (true) {
            var i = -1
            for (pos in positions) {
                if (pos != -1 && (i == -1 || pos < i)) {
                    i = pos
                }
            }
            if (i == -1) break
            if (i > n) {
                w.write(p.view(n, i))
                n = i
            }
            w.write(escapeHTMLByte(p[i])!!)
            n = i + 1
            for (k in 0 until positions.size) {
                val pos = positions[k]
                if (pos != -1 && pos < n) {
                    positions[k] = indexByte(p, n, htmlEscapedBytes[k])
                }
            }
        }
        if (n < l) {
            w.write(p.view(n))
        }
        return l
    }

    private fun writeShort(p: ByteArray): Int {
        var n = 0
        for (i in 0 until p.size) {
            val v = escapeHTMLByte(p[i]) ?: continue
            if (i > n) {
                w.write(p.view(n, i))
                n = i
            }
            w.write(v)
            n = i + 1
        }
        if (n < p.size) {
            w.write(p.view(n))
        }
        return p.size
    }

    override fun writeByte(c: Byte) {
        val escaped = escapeHTMLByte(c)
        if (escaped != null) w.write(escaped) else w.writeByte(c)
    }

    override fun writeRune(r: Char): Int {
        val rbuf = ByteArray(4)
        val n = encodeRune(rbuf, r)
        return write(rbuf.view(0, n))
    }

    override fun writeString(s: String): Int = write(stringToReadOnlyBytes(s))

    override fun flush() {
        w.flush()
    }
}

/** Writes a link URL escaped (util.URLEscape). */
private class LinkURLWriter(private val w: BufWriter) : BufWriter {
    override fun write(p: ByteArray): Int {
        w.write(urlEscape(p))
        return p.size
    }

    override fun writeByte(c: Byte) {
        write(byteArrayOf(c))
    }

    override fun writeRune(r: Char): Int {
        val rbuf = ByteArray(4)
        val n = encodeRune(rbuf, r)
        return write(rbuf.view(0, n))
    }

    override fun writeString(s: String): Int = write(stringToReadOnlyBytes(s))

    override fun flush() {
        w.flush()
    }
}

private val bDataImage = "data:image/".toByteArray()
private val bPng = "png;".toByteArray()
private val bGif = "gif;".toByteArray()
private val bJpeg = "jpeg;".toByteArray()
private val bWebp = "webp;".toByteArray()
private val bJs = "javascript:".toByteArray()
private val bVb = "vbscript:".toByteArray()
private val bFile = "file:".toByteArray()
private val bData = "data:".toByteArray()

private fun hasPrefix(s: ByteArray, prefix: ByteArray): Boolean =
    s.size >= prefix.size && go.bytes.equalFold(s.view(0, prefix.size), prefix)

/** IsDangerousURL returns true if the given url seems a potentially dangerous url, otherwise false. */
fun isDangerousURL(url: String): Boolean = isDangerousURLBytes(stringToReadOnlyBytes(url))

/** [isDangerousURL] of the bytes of a URL (the renderers have bytes: no string and back). */
internal fun isDangerousURLBytes(s: ByteArray): Boolean {
    if (hasPrefix(s, bDataImage) && s.size >= 11) {
        val v = s.view(11)
        if (hasPrefix(v, bPng) || hasPrefix(v, bGif) || hasPrefix(v, bJpeg) || hasPrefix(v, bWebp)) return false
        return true
    }
    return hasPrefix(s, bJs) || hasPrefix(s, bVb) || hasPrefix(s, bFile) || hasPrefix(s, bData)
}
