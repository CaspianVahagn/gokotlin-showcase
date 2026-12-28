package goktmark.extension

import goktmark.ast.KindDocument
import goktmark.ast.Node
import goktmark.ast.WalkContinue
import goktmark.ast.WalkSkipChildren
import goktmark.ast.WalkStatus
import goktmark.ast.isParagraph
import goktmark.ast.walk
import goktmark.extension.ast.KindFootnoteDefinition
import goktmark.extension.ast.KindFootnoteReference
import goktmark.parser.BlockParser
import goktmark.parser.Close
import goktmark.parser.Config
import goktmark.parser.Context
import goktmark.parser.Continue
import goktmark.parser.Extension
import goktmark.parser.HasChildren
import goktmark.parser.InlineParser
import goktmark.parser.NoChildren
import goktmark.parser.Option
import goktmark.parser.State
import goktmark.parser.withBlockParsers
import goktmark.parser.withInlineParsers
import goktmark.renderer.html.ListItemAttributeFilter
import goktmark.renderer.html.NodeRenderer
import goktmark.renderer.html.html
import goktmark.renderer.html.renderAttributes
import goktmark.renderer.html.withNodeRendererDecorator
import goktmark.renderer.html.withNodeRenderers
import goktmark.text.Reader
import goktmark.text.SingleLineValue
import goktmark.util.BufWriter
import goktmark.util.PrioritizedValue
import goktmark.util.b
import goktmark.util.escapeHTML
import goktmark.util.indentPosition
import goktmark.util.isBlank
import go.slices.sortFunc
import goktmark.extension.ast.FootnoteDefinition as FootnoteDefinitionNode
import goktmark.extension.ast.FootnoteReference as FootnoteReferenceNode
import goktmark.renderer.html.Config as HTMLConfig

// {{{ Data

/** A FootnoteReference interface represents a footnote reference data object. */
interface FootnoteReference {
    /** Label returns the label of the footnote reference. */
    fun label(): ByteArray

    /** Index returns the display index of the referenced footnote definition. */
    fun index(): Int

    /** RefIndex returns the position of this reference among all references to the same footnote definition (0-based). */
    fun refIndex(): Int
}

private class FootnoteRefInfo(private val label: ByteArray) : FootnoteReference {
    var index = -1
    var refIndex = -1

    override fun label(): ByteArray = label

    override fun index(): Int = index

    override fun refIndex(): Int = refIndex
}

private fun newFootnoteReferenceFromNode(node: FootnoteReferenceNode, src: ByteArray): FootnoteReference = FootnoteRefInfo(node.label.bytes(src))

/** A FootnoteDefinition interface represents a footnote definition data object. */
interface FootnoteDefinition {
    /** Label returns the label of the footnote definition. */
    fun label(): ByteArray
}

private class FootnoteDefInfo(private val label: ByteArray) : FootnoteDefinition {
    override fun label(): ByteArray = label
}

private fun newFootnoteDefinitionFromNode(node: FootnoteDefinitionNode, src: ByteArray): FootnoteDefinition = FootnoteDefInfo(node.label.bytes(src))

/** Footnotes manages footnote definitions and references during parsing. */
interface Footnotes {
    /** AddDefinition registers a footnote definition. */
    fun addDefinition(def: FootnoteDefinition)

    /** AddReference registers a footnote reference. It returns false if no matching definition is found for the reference's label. */
    fun addReference(ref: FootnoteReference): Boolean

    /** FindByLabel returns the FootnoteDefinition matching the given label, or null. */
    fun findByLabel(label: ByteArray): FootnoteDefinition?
}

private class DefData(val def: FootnoteDefinition) {
    var index = -1
    val references = ArrayList<Int>()
}

private class FootnotesImpl : Footnotes {
    private var definitionIndex = 1
    private val defsByLabel = HashMap<String, DefData>()

    override fun addDefinition(def: FootnoteDefinition) {
        val key = def.label().unsafeString()
        if (key in defsByLabel) return
        defsByLabel[key] = DefData(def)
    }

    override fun addReference(ref: FootnoteReference): Boolean {
        val key = ref.label().unsafeString()
        val dd = defsByLabel[key] ?: return false
        if (dd.index < 0) {
            dd.index = definitionIndex
            definitionIndex++
        }
        val lr = ref as FootnoteRefInfo
        lr.index = dd.index
        lr.refIndex = dd.references.size
        dd.references.add(lr.refIndex)
        return true
    }

    override fun findByLabel(label: ByteArray): FootnoteDefinition? = defsByLabel[label.unsafeString()]?.def
}

private val footnoteContextKey = goktmark.parser.newContextKey()

/** ContextFootnotes returns the Footnotes stored in the given parser.Context. If no Footnotes have been created yet, it creates one and stores it. */
fun contextFootnotes(pc: Context): Footnotes = pc.computeIfAbsent(footnoteContextKey) { FootnotesImpl() } as Footnotes

// }}}

// {{{ Renderer context helpers

private val footnoteDefsKey = goktmark.renderer.newContextKey()
private val footnoteDefsInfoKey = goktmark.renderer.newContextKey()

private class DefInfo {
    var index = -1
    val references = ArrayList<Int>()
}

// }}}

// {{{ Block parser

private class FootnoteBlockParser : BlockParser {
    override fun trigger(): ByteArray = byteArrayOf('['.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val (line, segment) = reader.peekLine()
        if (line == null) return null
        var pos = pc.blockOffset()
        if (pos < 0 || line[pos] != '['.b) return null
        pos++
        if (pos > line.size - 1 || line[pos] != '^'.b) return null
        val open = pos + 1
        val closure = findLabelClosure(line.view(pos + 1))
        val closes = pos + 1 + closure
        val next = closes + 1
        if (closure > -1) {
            if (next >= line.size || line[next] != ':'.b) return null
        } else {
            return null
        }
        val padding = segment.padding
        val labelStart = segment.start + open - padding
        val labelStop = segment.start + closes - padding
        val label = SingleLineValue(reader.decoder(), "", labelStart, labelStop)
        if (isBlank(label.bytes(reader.source()))) return null
        val item = FootnoteDefinitionNode(label)

        pos = next + 1 - padding
        if (pos >= line.size) {
            reader.advance(pos)
            return Pair(item, NoChildren)
        }
        reader.advanceAndSetPadding(pos, padding)
        return Pair(item, HasChildren)
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State {
        val (line, _) = reader.peekLine()
        if (line == null || isBlank(line)) return Continue or HasChildren
        val (childpos, padding) = indentPosition(line, reader.lineOffset(), 4)
        if (childpos < 0) return Close
        reader.advanceAndSetPadding(childpos, padding)
        return Continue or HasChildren
    }

    override fun close(node: Node, reader: Reader, pc: Context) {
        val fn = node as FootnoteDefinitionNode
        val fns = contextFootnotes(pc)
        fns.addDefinition(newFootnoteDefinitionFromNode(fn, reader.source()))
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

private val defaultFootnoteBlockParser: BlockParser = FootnoteBlockParser()

// }}}

// {{{ Inline parser

private class FootnoteParser : InlineParser {
    override fun trigger(): ByteArray = byteArrayOf('!'.b, '['.b)

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        val (line, segment) = block.peekLine()
        if (line == null) return null
        var pos = 1
        if (line.size > 0 && line[0] == '!'.b) {
            pos++
        }
        if (pos >= line.size || line[pos] != '^'.b) return null
        pos++
        if (pos >= line.size) return null
        val open = pos
        val closure = findLabelClosure(line.view(pos))
        if (closure < 0) return null
        val closes = pos + closure
        val label = SingleLineValue(block.decoder(), "", segment.start + open, segment.start + closes)
        block.advance(closes + 1)

        val fns = contextFootnotes(pc)
        val ref = FootnoteReferenceNode(label)
        val lr = newFootnoteReferenceFromNode(ref, block.source())
        if (!fns.addReference(lr)) return null
        ref.index = lr.index()
        ref.refIndex = lr.refIndex()

        if (line[0] == '!'.b) {
            parent.appendChild(goktmark.ast.Text(SingleLineValue(block.decoder(), "", segment.start, segment.start + 1)))
        }

        return ref
    }
}

private val defaultFootnoteParser: InlineParser = FootnoteParser()

private fun findLabelClosure(bs: ByteArray): Int {
    var i = 0
    val lim = minOf(bs.size, 999) // apply same limit as CommonMark link labels
    while (i < lim) {
        val c = bs[i]
        if (c == '\\'.b && i + 1 < bs.size && bs[i + 1] == ']'.b) {
            i += 2
            continue
        }
        if (c == ']'.b) return i
        i++
    }
    return -1
}

// }}}

// {{{ Renderer config and options

class FootnoteHTMLRendererConfig {
    internal var xhtml = false
    internal var idPrefix: ByteArray? = null
    internal var idPrefixFunction: ((Node) -> ByteArray?)? = null
    internal var linkTitle: ByteArray = "".encodeToByteArray()
    internal var backlinkTitle: ByteArray = "".encodeToByteArray()
    internal var linkClass: ByteArray = "footnote-ref".encodeToByteArray()
    internal var backlinkClass: ByteArray = "footnote-backref".encodeToByteArray()
    internal var backlinkHTML: ByteArray = "&#x21a9;&#xfe0e;".encodeToByteArray()
}

/** FootnoteHTMLRendererOption interface is a functional option interface for the extension. */
fun interface FootnoteHTMLRendererOption {
    fun applyFootnoteHTMLRendererOption(c: FootnoteHTMLRendererConfig)
}

/** WithIDPrefix is a functional option that is a prefix for the id attributes generated by footnotes. */
fun withIDPrefix(a: String) = a.encodeToByteArray().let { v -> FootnoteHTMLRendererOption { c -> c.idPrefix = v } }

/** WithIDPrefixFunction is a functional option that is a prefix for the id attributes generated by footnotes. */
fun withIDPrefixFunction(a: (Node) -> ByteArray?) = FootnoteHTMLRendererOption { c -> c.idPrefixFunction = a }

/** WithLinkTitle is a functional option that is an optional title attribute for footnote links. */
fun withLinkTitle(a: String) = a.encodeToByteArray().let { v -> FootnoteHTMLRendererOption { c -> c.linkTitle = v } }

/** WithBacklinkTitle is a functional option that is an optional title attribute for footnote backlinks. */
fun withBacklinkTitle(a: String) = a.encodeToByteArray().let { v -> FootnoteHTMLRendererOption { c -> c.backlinkTitle = v } }

/** WithLinkClass is a functional option that is a class for footnote links. */
fun withLinkClass(a: String) = a.encodeToByteArray().let { v -> FootnoteHTMLRendererOption { c -> c.linkClass = v } }

/** WithBacklinkClass is a functional option that is a class for footnote backlinks. */
fun withBacklinkClass(a: String) = a.encodeToByteArray().let { v -> FootnoteHTMLRendererOption { c -> c.backlinkClass = v } }

/** WithBacklinkHTML is an HTML content for footnote backlinks. */
fun withBacklinkHTML(a: String) = a.encodeToByteArray().let { v -> FootnoteHTMLRendererOption { c -> c.backlinkHTML = v } }

// }}}

// {{{ Renderer extension

private val EMPTY_PREFIX = ByteArray(0)

private fun footnoteIDPrefix(config: FootnoteHTMLRendererConfig, node: Node): ByteArray {
    val prefix = config.idPrefix
    if (prefix != null) return prefix
    val f = config.idPrefixFunction
    if (f != null) return f(node) ?: EMPTY_PREFIX
    return EMPTY_PREFIX
}

private class FootnoteHTMLRendererExtension(private val config: FootnoteHTMLRendererConfig) : goktmark.renderer.html.Extension {
    private fun renderFootnoteReference(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (!entering) return WalkContinue
        val n = node as FootnoteReferenceNode
        val index = n.index.toString()

        var refCount = 1
        val info = footnoteDefsInfo(node, source, rc)[n.label.str(source)]
        if (info != null) {
            refCount = info.references.size
        }

        w.html {
            tag("sup", {
                attr("id") {
                    +footnoteIDPrefix(config, node)
                    +"fnref"
                    if (n.refIndex > 0) {
                        +n.refIndex.toString()
                    }
                    +":"
                    +index
                }
            }) {
                tag("a", {
                    attr("href") {
                        +"#"
                        +footnoteIDPrefix(config, node)
                        +"fn:"
                        +index
                    }
                    attr("class") { +applyFootnoteTemplate(config.linkClass, n.index, refCount) }
                    if (config.linkTitle.size > 0) {
                        attr("title") { +escapeHTML(applyFootnoteTemplate(config.linkTitle, n.index, refCount)) }
                    }
                    attr("role") { +"doc-noteref" }
                }) {
                    +index
                }
            }
        }

        return WalkContinue
    }

    override fun rendererOptions(c: goktmark.renderer.Config): List<goktmark.renderer.html.Option> {
        if ((c as HTMLConfig).xhtml) {
            config.xhtml = true
        }

        val decorator = FootnoteDecorator(config)
        return listOf(
            withNodeRenderers(
                mapOf(
                    KindFootnoteReference to NodeRenderer(::renderFootnoteReference),
                    KindFootnoteDefinition to NodeRenderer { _, _, _, _, _ -> WalkSkipChildren },
                ),
            ),
            withNodeRendererDecorator(KindDocument) { next -> decorator.decorate(next) },
        )
    }
}

/** NewFootnoteHTMLRenderer returns a new html.Extension for footnotes. */
fun newFootnoteHTMLRenderer(vararg opts: FootnoteHTMLRendererOption): goktmark.renderer.html.Extension =
    FootnoteHTMLRendererExtension(FootnoteHTMLRendererConfig().apply { opts.forEach { it.applyFootnoteHTMLRendererOption(this) } })

// }}}

// {{{ PostRender hook

/** The definitions by label (the last one of a label wins) and the reference data by label of a document. */
private fun collectFootnotes(root: Node, source: ByteArray): Pair<HashMap<String, FootnoteDefinitionNode>, HashMap<String, DefInfo>> {
    val defsMap = HashMap<String, FootnoteDefinitionNode>()
    val infos = HashMap<String, DefInfo>()
    walk(root) { node, entering ->
        if (entering) {
            if (node is FootnoteDefinitionNode) {
                val label = node.label.str(source)
                defsMap[label] = node
                if (label !in infos) infos[label] = DefInfo()
            } else if (node is FootnoteReferenceNode) {
                val info = infos.getOrPut(node.label.str(source)) { DefInfo() }
                if (info.index < 0) {
                    info.index = node.index
                }
                info.references.add(node.refIndex)
            }
        }
        WalkContinue
    }
    return defsMap to infos
}

private fun footnoteDefsInfo(node: Node, source: ByteArray, rc: goktmark.renderer.Context): HashMap<String, DefInfo> {
    @Suppress("UNCHECKED_CAST")
    val cached = rc.get(footnoteDefsInfoKey) as? HashMap<String, DefInfo>
    if (cached != null) return cached
    var root = node
    while (true) {
        root = root.parent ?: break
    }
    val (_, infos) = collectFootnotes(root, source)
    rc.set(footnoteDefsInfoKey, infos)
    return infos
}

private class DefEntry(val node: FootnoteDefinitionNode, val info: DefInfo)

private class FootnoteDecorator(private val config: FootnoteHTMLRendererConfig) {
    fun decorate(next: NodeRenderer): NodeRenderer = NodeRenderer { w, source, node, entering, rc ->
        render(next, w, source, node, entering, rc)
    }

    private fun render(next: NodeRenderer, w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (entering) {
            val (defsMap, infos) = collectFootnotes(node, source)
            rc.set(footnoteDefsKey, defsMap)
            rc.set(footnoteDefsInfoKey, infos)
            return next.render(w, source, node, entering, rc)
        }

        val rawDefsMap = rc.get(footnoteDefsKey)
        val rawInfos = rc.get(footnoteDefsInfoKey)
        if (rawDefsMap == null || rawInfos == null) return next.render(w, source, node, entering, rc)
        @Suppress("UNCHECKED_CAST")
        val defsMap = rawDefsMap as HashMap<String, FootnoteDefinitionNode>
        @Suppress("UNCHECKED_CAST")
        val infos = rawInfos as HashMap<String, DefInfo>

        val referenced = ArrayList<DefEntry>()
        for ((label, info) in infos) {
            if (info.references.size > 0) {
                val def = defsMap[label]
                if (def != null) {
                    referenced.add(DefEntry(def, info))
                }
            }
        }
        if (referenced.size == 0) return next.render(w, source, node, entering, rc)

        // The indices are distinct, so the order does not depend on the map iteration.
        sortFunc(referenced) { a, b -> a.info.index - b.info.index }

        w.writeString("<div class=\"footnotes\" role=\"doc-endnotes\">\n")
        if (config.xhtml) {
            w.writeString("<hr />\n")
        } else {
            w.writeString("<hr>\n")
        }
        w.writeString("<ol>\n")

        for (entry in referenced) {
            renderDefinition(w, source, entry.node, entry.info, rc)
        }

        w.writeString("</ol>\n")
        w.writeString("</div>\n")

        return next.render(w, source, node, entering, rc)
    }

    private fun renderDefinition(w: BufWriter, source: ByteArray, def: FootnoteDefinitionNode, info: DefInfo, rc: goktmark.renderer.Context) {
        val index = info.index.toString()
        w.writeString("<li id=\"")
        w.write(footnoteIDPrefix(config, def))
        w.writeString("fn:")
        w.writeString(index)
        w.writeString("\"")
        if (def.attributes() != null) {
            renderAttributes(w, source, def, ListItemAttributeFilter, rc)
        }
        w.writeString(">\n")

        var lastPara: Node? = null
        val lc = def.lastChild
        if (lc != null && isParagraph(lc)) {
            lastPara = lc
        }

        var child = def.firstChild
        while (child != null) {
            if (child === lastPara) {
                renderParagraphWithBacklinks(w, source, child, info, rc)
            } else {
                rc.render(w, source, child)
            }
            child = child.nextSibling
        }

        if (lastPara == null && info.references.size > 0) {
            renderBacklinks(w, def, info)
        }

        w.writeString("</li>\n")
    }

    private fun renderParagraphWithBacklinks(w: BufWriter, source: ByteArray, para: Node, info: DefInfo, rc: goktmark.renderer.Context) {
        w.writeString("<p>")
        var child = para.firstChild
        while (child != null) {
            rc.render(w, source, child)
            child = child.nextSibling
        }
        renderBacklinks(w, para, info)
        w.writeString("</p>\n")
    }

    private fun renderBacklinks(w: BufWriter, node: Node, info: DefInfo) {
        val index = info.index.toString()
        val refCount = info.references.size
        for (refIdx in info.references) {
            w.html {
                +"&#160;"
                tag("a", {
                    attr("href") {
                        +"#"
                        +footnoteIDPrefix(config, node)
                        +"fnref"
                        if (refIdx > 0) {
                            +refIdx.toString()
                        }
                        +":"
                        +index
                    }
                    attr("class") { +applyFootnoteTemplate(config.backlinkClass, info.index, refCount) }
                    if (config.backlinkTitle.size > 0) {
                        attr("title") { +escapeHTML(applyFootnoteTemplate(config.backlinkTitle, info.index, refCount)) }
                    }
                    attr("role") { +"doc-backlink" }
                }) {
                    +applyFootnoteTemplate(config.backlinkHTML, info.index, refCount)
                }
            }
        }
    }
}

// }}}

// {{{ Parser extension

private class FootnoteParserExtension : Extension {
    override fun parserOptions(cfg: Config): List<Option> = listOf(
        withBlockParsers(PrioritizedValue(defaultFootnoteBlockParser, 999)),
        withInlineParsers(PrioritizedValue(defaultFootnoteParser, 101)),
    )
}

/** NewFootnoteParser returns a new parser.Extension for parsing PHP Markdown Extra footnotes. */
fun newFootnoteParser(): Extension = FootnoteParserExtension()

// }}}

private val TEMPLATE_INDEX = "^^".encodeToByteArray()
private val TEMPLATE_REF_COUNT = "%%".encodeToByteArray()

private fun applyFootnoteTemplate(b: ByteArray, index: Int, refCount: Int): ByteArray {
    var fast = true
    for (i in 1 until b.size) {
        val c = b[i]
        if (b[i - 1] == '^'.b && c == '^'.b) {
            fast = false
            break
        }
        if (b[i - 1] == '%'.b && c == '%'.b) {
            fast = false
            break
        }
    }
    if (fast) return b
    val ret = go.bytes.replaceAll(b, TEMPLATE_INDEX, index.toString().encodeToByteArray())
    return go.bytes.replaceAll(ret, TEMPLATE_REF_COUNT, refCount.toString().encodeToByteArray())
}
