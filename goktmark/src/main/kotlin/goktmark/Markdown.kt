// Package goktmark is the gokotlin port of goldmark v2.2.0 (upstream's package.go holds only the package comment).
//
// This file is goktmark's own: a configuration DSL over upstream's functional options. goldmark v2 has no `goldmark.New`; a program
// builds a parser and a renderer and gives each its options and the extension's two halves. [markdown] does both in one block:
//
//     val md = markdown {
//         parser { attribute = true; autoHeadingID = true }
//         html { unsafe = true; xhtml = true }
//         gfm()
//         footnote { backlinkHTML = "^" }
//     }
//     md.convert(source, out)
//
// Every setting becomes the upstream option of the same name (`withAttribute()`, `withUnsafe()`, `newGFMParser()` +
// `newGFMHTMLRenderer()`, ...), in the order of the block, so the result is the parser and renderer that the options would build;
// the functional options stay available for everything the DSL does not name (`option(...)`). The builders are inline: the Go is
// straight-line code on the builder objects, no closure (README "DSL").
package goktmark

import gokotlin.GoName
import goktmark.extension.FootnoteHTMLRendererOption
import goktmark.extension.LinkifyParserOption
import goktmark.extension.TableCellAlignDefault
import goktmark.extension.TableCellAlignMethod
import goktmark.extension.TypographerParserOption
import goktmark.extension.newDefinitionListHTMLRenderer
import goktmark.extension.newDefinitionListParser
import goktmark.extension.newFootnoteHTMLRenderer
import goktmark.extension.newFootnoteParser
import goktmark.extension.newGFMHTMLRenderer
import goktmark.extension.newGFMParser
import goktmark.extension.newLinkifyParser
import goktmark.extension.newStrikethroughHTMLRenderer
import goktmark.extension.newStrikethroughParser
import goktmark.extension.newTableHTMLRenderer
import goktmark.extension.newTableParser
import goktmark.extension.newTaskListItemHTMLRenderer
import goktmark.extension.newTaskListItemParser
import goktmark.extension.newTypographerParser
import goktmark.extension.withBacklinkClass
import goktmark.extension.withBacklinkHTML
import goktmark.extension.withBacklinkTitle
import goktmark.extension.withIDPrefix
import goktmark.extension.withIDPrefixFunction
import goktmark.extension.withLinkClass
import goktmark.extension.withLinkTitle
import goktmark.extension.withTableCellAlignMethod
import goktmark.ast.Node
import goktmark.parser.IDGenerator
import goktmark.parser.ParseDelimiterFunc
import goktmark.parser.Parser
import goktmark.parser.newParser
import goktmark.parser.withAttribute
import goktmark.parser.withAutoHeadingID
import goktmark.parser.withDefaultParsers
import goktmark.parser.withEscapedSpace
import goktmark.parser.withIDGenerator
import goktmark.parser.withParseDelimiterFunc
import goktmark.renderer.Renderer
import goktmark.renderer.html.LineBreakStrategy
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withHardWraps
import goktmark.renderer.html.withLineBreakStrategy
import goktmark.renderer.html.withUnsafe
import goktmark.renderer.html.withXHTML
import goktmark.parser.Extension as ParserExtension
import goktmark.parser.Option as ParserOption
import goktmark.renderer.html.Extension as HTMLExtension
import goktmark.renderer.html.Option as HTMLOption

/** Marks the receivers of the configuration DSL: inside `html { }` the members of the outer `markdown { }` need `this@markdown`. */
@DslMarker
annotation class MarkdownDsl

/** A parser and an HTML renderer configured together, the result of [markdown]. */
class Markdown internal constructor(val parser: Parser, val renderer: Renderer) {
    /** Convert parses [source] and renders its AST as HTML into [w] (goldmark v1's `Markdown.Convert`). */
    fun convert(source: ByteArray, w: go.io.Writer) {
        renderer.render(w, source, parser.parse(source))
    }
}

/**
 * The parser settings (upstream's parser options). Each `true` flag is the option of the same name; [option] adds any other one
 * (`withBlockParsers`, `withASTTransformers`, ...).
 */
@MarkdownDsl
class ParserSettings @PublishedApi internal constructor() {
    /** `parser.WithAttribute()`: custom attributes `{#id .class key=value}` after headings (and definition terms). */
    var attribute = false

    /** `parser.WithAutoHeadingID()`: an id for every heading. */
    var autoHeadingID = false

    /** `parser.WithEscapedSpace()`: a `\`-escaped space does not trigger parsers. */
    var escapedSpace = false

    /** `parser.WithDefaultParsers(false)` when false: no CommonMark parsers (only those of the options and extensions). */
    var defaultParsers = true

    /** `parser.WithIDGenerator(g)`: the generator of the heading ids. */
    var idGenerator: IDGenerator? = null

    /** `parser.WithParseDelimiterFunc(f)`: the delimiter function of the emphasis parser. */
    var parseDelimiterFunc: ParseDelimiterFunc? = null

    @PublishedApi internal val options = ArrayList<ParserOption>()

    /** Adds upstream options as they are, after the settings above. */
    fun option(vararg opts: ParserOption) {
        options.addAll(opts)
    }

    @PublishedApi internal fun addTo(to: MutableList<ParserOption>) {
        if (attribute) to += withAttribute()
        if (autoHeadingID) to += withAutoHeadingID()
        if (escapedSpace) to += withEscapedSpace()
        if (!defaultParsers) to += withDefaultParsers(false)
        idGenerator?.let { to += withIDGenerator(it) }
        parseDelimiterFunc?.let { to += withParseDelimiterFunc(it) }
        to += options
    }
}

/** The HTML renderer settings (upstream's html options); [option] adds any other one (`withNodeRenderer`, ...). */
@MarkdownDsl
class HTMLSettings @PublishedApi internal constructor() {
    /** `html.WithUnsafe()`: raw HTML and dangerous URLs as they are. */
    var unsafe = false

    /** `html.WithXHTML()`: `<br />`, `<hr />`, `<img ... />`. */
    var xhtml = false

    /** `html.WithHardWraps()`: soft line breaks as `<br>`. */
    var hardWraps = false

    /** `html.WithLineBreakStrategy(s)`: which soft line breaks stay newlines (e.g. CSSText3LineBreakStrategy for CJK). */
    var lineBreakStrategy: LineBreakStrategy? = null

    @PublishedApi internal val options = ArrayList<HTMLOption>()

    /** Adds upstream options as they are, after the settings above. */
    fun option(vararg opts: HTMLOption) {
        options.addAll(opts)
    }

    @PublishedApi internal fun addTo(to: MutableList<HTMLOption>) {
        if (unsafe) to += withUnsafe()
        if (xhtml) to += withXHTML()
        if (hardWraps) to += withHardWraps()
        lineBreakStrategy?.let { to += withLineBreakStrategy(it) }
        to += options
    }
}

/** The footnote renderer settings; null keeps upstream's default. */
@MarkdownDsl
class FootnoteSettings @PublishedApi internal constructor() {
    /** `WithIDPrefix`: a prefix of the generated id attributes. */
    var idPrefix: String? = null

    /** `WithIDPrefixFunction`: the id prefix per document node (used when [idPrefix] is null). */
    var idPrefixFunction: ((Node) -> ByteArray?)? = null

    /** `WithLinkTitle`: the title of the footnote links (`^[%v]` is the index). */
    var linkTitle: String? = null

    /** `WithBacklinkTitle`: the title of the backlinks. */
    var backlinkTitle: String? = null

    /** `WithLinkClass`: the class of the footnote links (default `footnote-ref`). */
    var linkClass: String? = null

    /** `WithBacklinkClass`: the class of the backlinks (default `footnote-backref`). */
    var backlinkClass: String? = null

    /** `WithBacklinkHTML`: the content of the backlinks (default `&#x21a9;&#xfe0e;`). */
    var backlinkHTML: String? = null

    @PublishedApi internal fun options(): List<FootnoteHTMLRendererOption> = buildList {
        idPrefix?.let { add(withIDPrefix(it)) }
        idPrefixFunction?.let { add(withIDPrefixFunction(it)) }
        linkTitle?.let { add(withLinkTitle(it)) }
        backlinkTitle?.let { add(withBacklinkTitle(it)) }
        linkClass?.let { add(withLinkClass(it)) }
        backlinkClass?.let { add(withBacklinkClass(it)) }
        backlinkHTML?.let { add(withBacklinkHTML(it)) }
    }
}

/** The receiver of [markdown]: the settings of both sides and the extensions, in the order they are given. */
@MarkdownDsl
class MarkdownBuilder @PublishedApi internal constructor() {
    @PublishedApi internal val parserOptions = ArrayList<ParserOption>()
    @PublishedApi internal val rendererOptions = ArrayList<HTMLOption>()

    /** The parser settings: `parser { attribute = true }`. */
    inline fun parser(configure: ParserSettings.() -> Unit) {
        ParserSettings().apply(configure).addTo(parserOptions)
    }

    /** The HTML renderer settings: `html { unsafe = true }`. */
    inline fun html(configure: HTMLSettings.() -> Unit) {
        HTMLSettings().apply(configure).addTo(rendererOptions)
    }

    /** An extension of either side or of both (`parser.WithExtensions` and `html.WithExtensions`). */
    fun extension(parser: ParserExtension? = null, renderer: HTMLExtension? = null) {
        parser?.let { parserOptions += goktmark.parser.withExtensions(it) }
        renderer?.let { rendererOptions += goktmark.renderer.html.withExtensions(it) }
    }

    /** GitHub Flavored Markdown: table, strikethrough, linkify and task list (`NewGFMParser`, `NewGFMHTMLRenderer`). */
    fun gfm() = extension(newGFMParser(), newGFMHTMLRenderer())

    /** GFM tables alone; [alignMethod] is `WithTableCellAlignMethod`. */
    fun table(alignMethod: TableCellAlignMethod = TableCellAlignDefault) =
        extension(newTableParser(), newTableHTMLRenderer(withTableCellAlignMethod(alignMethod)))

    /** `~~strikethrough~~` alone. */
    fun strikethrough() = extension(newStrikethroughParser(), newStrikethroughHTMLRenderer())

    /** Autolinks without `<>` alone (`WithAllowedProtocols`, `WithURLRegexp`, ... as [opts]). */
    fun linkify(vararg opts: LinkifyParserOption) = extension(newLinkifyParser(*opts))

    /** `- [x]` task list items alone. */
    fun taskList() = extension(newTaskListItemParser(), newTaskListItemHTMLRenderer())

    /** Footnotes `[^1]`: `footnote { idPrefix = "doc-" }`. */
    inline fun footnote(configure: FootnoteSettings.() -> Unit = {}) {
        extension(newFootnoteParser(), newFootnoteHTMLRenderer(*FootnoteSettings().apply(configure).options().toTypedArray()))
    }

    /** PHP Markdown Extra definition lists; [attribute] parses `{...}` after a term even without `parser { attribute = true }`. */
    fun definitionList(attribute: Boolean = false) = extension(
        if (attribute) newDefinitionListParser(goktmark.extension.withAttribute()) else newDefinitionListParser(),
        newDefinitionListHTMLRenderer(),
    )

    /** Smart punctuation: quotes, dashes, ellipsis (`WithTypographicSubstitutions` and others as [opts]). */
    fun typographer(vararg opts: TypographerParserOption) = extension(newTypographerParser(*opts))

    @PublishedApi internal fun build(): Markdown =
        Markdown(newParser(*parserOptions.toTypedArray()), newRenderer(*rendererOptions.toTypedArray()))
}

/** Builds a parser and an HTML renderer from one block of settings (see the file comment). */
// @GoName: a function named like a class of its package (`markdown`, `Markdown`) would be `Markdown_2` in Go (`New` is goldmark v1's name).
@GoName("New")
inline fun markdown(configure: MarkdownBuilder.() -> Unit = {}): Markdown = MarkdownBuilder().apply(configure).build()
