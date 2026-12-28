// Package parser contains stuff that are related to parsing a Markdown text.
package goktmark.parser

import goktmark.ast.Document
import goktmark.ast.KindHeading
import goktmark.ast.KindText
import goktmark.ast.LinkReferenceDefinition
import goktmark.ast.Node
import goktmark.ast.NodeBase
import goktmark.ast.NodeDump
import goktmark.ast.NodeKind
import goktmark.ast.Paragraph
import goktmark.ast.PrettyPrintOption
import goktmark.ast.Text
import goktmark.ast.BaseBlock
import goktmark.ast.BlockNode
import goktmark.ast.isParagraph
import goktmark.text.BlockReader
import goktmark.text.Decoder
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.text.newSingleLineValueFromSegment
import goktmark.text.newBlockReader
import goktmark.text.resetBlockReader
import goktmark.text.newDecoder
import goktmark.text.newReader
import goktmark.text.withEscapedSpace
import goktmark.util.PrioritizedValue
import goktmark.util.b
import goktmark.util.bytesToReadOnlyString
import goktmark.util.indentWidth
import goktmark.util.isAlphaNumeric
import goktmark.util.isPunct
import goktmark.util.isSpace
import goktmark.util.prioritized
import goktmark.util.sortByPriority
import goktmark.util.stringToReadOnlyBytes
import goktmark.util.toLinkReference
import goktmark.util.trimLeftSpace
import goktmark.util.trimRightSpace
import goktmark.util.u
import goktmark.util.utf8Len

/** A LinkDefinition interface represents a link definition in Markdown text. */
interface LinkDefinition {
    /** Label returns a label of the link definition. */
    fun label(): ByteArray

    /** Destination returns a destination(URL) of the link definition. */
    fun destination(): ByteArray

    /** Title returns a title of the link definition. */
    fun title(): ByteArray
}

private class LinkDefinitionImpl(
    val node: LinkReferenceDefinition?,
    private val labelBytes: ByteArray,
    private val destinationBytes: ByteArray,
    private val titleBytes: ByteArray,
) : LinkDefinition {
    override fun label(): ByteArray = labelBytes

    override fun destination(): ByteArray = destinationBytes

    override fun title(): ByteArray = titleBytes

    override fun toString(): String =
        "LinkDefinition{Label:${labelBytes.toGoString()}, Destination:${destinationBytes.toGoString()}, Title:${titleBytes.toGoString()}}"
}

/** NewLinkDefinition returns a new LinkDefinition. */
fun newLinkDefinition(label: ByteArray, destination: ByteArray, title: ByteArray): LinkDefinition =
    LinkDefinitionImpl(null, label, destination, title)

internal fun newLinkDefinitionFromNode(v: LinkReferenceDefinition, src: ByteArray): LinkDefinition =
    LinkDefinitionImpl(v, v.label.bytes(src), v.destination.bytes(src), v.title.bytes(src))

/** The node of a definition made from a LinkReferenceDefinition, null for one made by [newLinkDefinition]. */
internal fun linkDefinitionNode(def: LinkDefinition): LinkReferenceDefinition? = (def as? LinkDefinitionImpl)?.node

/**
 * An IDGenerator generates element IDs from a value and node kind.
 * Implementations should return a base ID; uniqueness is handled by IDs.
 */
interface IDGenerator {
    /** Generate generates a base element id for the given value and node kind. */
    fun generate(value: ByteArray, kind: NodeKind): ByteArray
}

/** IDs is a collection of element ids, tracking uniqueness across a parse. */
class IDs internal constructor(internal var generator: IDGenerator) {
    private var values: HashMap<String, Boolean>? = null
    private var n: HashMap<String, Int>? = null

    /**
     * Generate generates a unique element id for the given value and node kind.
     * If the base id from the generator is already used, a numeric suffix is appended.
     */
    fun generate(value: ByteArray, kind: NodeKind): ByteArray {
        val result = generator.generate(value, kind)
        val key = bytesToReadOnlyString(result)
        val vs = values
        if (vs == null || key !in vs) {
            used()[key] = true
            counts()[key] = 0
            return result
        }
        val ns = counts()
        var cur = ns[key] ?: 0
        while (true) {
            cur++
            val newResult = "$key-$cur"
            if (vs[newResult] != true) {
                vs[newResult] = true
                ns[key] = cur
                return stringToReadOnlyBytes(newResult)
            }
        }
    }

    /** Put marks the given element id as used. */
    fun put(value: ByteArray) {
        used()[bytesToReadOnlyString(value)] = true
    }

    private fun used(): HashMap<String, Boolean> = values ?: HashMap<String, Boolean>().also { values = it }

    private fun counts(): HashMap<String, Int> = n ?: HashMap<String, Int>().also { n = it }
}

/**
 * NewIDs returns a new IDs. By default, the default IDGenerator is used.
 * Upstream's IDsOption (only WithIDGenerator) is the parameter.
 */
fun newIDs(vararg opts: IDsOption): IDs {
    val c = IDsConfig()
    for (opt in opts) {
        opt.setIDsOption(c)
    }
    return IDs(c.idGenerator ?: DefaultIDGenerator())
}

class IDsConfig {
    internal var idGenerator: IDGenerator? = null
}

/** An IDsOption is an interface for options that can be passed to NewIDs. */
interface IDsOption {
    fun setIDsOption(c: IDsConfig)
}

private class DefaultIDGenerator : IDGenerator {
    override fun generate(value: ByteArray, kind: NodeKind): ByteArray {
        val v = trimRightSpace(trimLeftSpace(value))
        val result = ByteBuilder(v.size)
        var i = 0
        while (i < v.size) {
            var c = v[i]
            val l = utf8Len(c)
            i += l
            if (l != 1) continue
            if (isAlphaNumeric(c)) {
                if ('A'.b <= c && c <= 'Z'.b) {
                    c = (c + ('a' - 'A')).toByte()
                }
                result.append(c)
            } else if (isSpace(c) || c == '-'.b || c == '_'.b) {
                result.append('-'.b)
            }
        }
        if (result.length == 0) {
            if (kind == KindHeading) return stringToReadOnlyBytes("heading")
            return stringToReadOnlyBytes("id")
        }
        return result.bytes()
    }
}

/** ContextKey is a key that is used to set arbitrary values to the context. */
value class ContextKey internal constructor(val id: Int)

/** ContextKeyMax is a maximum value of the ContextKey. */
var ContextKeyMax: ContextKey = ContextKey(0)

/** NewContextKey return a new ContextKey value. */
fun newContextKey(): ContextKey {
    ContextKeyMax = ContextKey(ContextKeyMax.id + 1)
    return ContextKeyMax
}

/** A Context interface holds a information that are necessary to parse Markdown text. */
interface Context {
    /** Get returns a value associated with the given key. */
    fun get(key: ContextKey): Any?

    /** ComputeIfAbsent computes a value if a value associated with the given key is absent and returns the value. */
    fun computeIfAbsent(key: ContextKey, f: () -> Any): Any

    /** Set sets the given value to the context. */
    fun set(key: ContextKey, value: Any?)

    /** AddLinkDefinition adds the given link definition to this context. */
    fun addLinkDefinition(ref: LinkDefinition)

    /** LinkDefinition returns a link definition associated with the given label, or null. */
    fun linkDefinition(label: String): LinkDefinition?

    /** LinkDefinitions returns a list of link definitions. */
    fun linkDefinitions(): List<LinkDefinition>

    /** IDs returns a collection of the element ids. */
    fun ids(): IDs

    /**
     * BlockOffset returns a first non-space character position on current line.
     * This value is valid only for BlockParser.Open. BlockOffset returns -1 if there is no current line (EOF).
     */
    fun blockOffset(): Int

    /** SetBlockOffset sets a first non-space character position on current line. This value is valid only for BlockParser.Open. */
    fun setBlockOffset(v: Int)

    /**
     * BlockIndent returns an indent width on current line.
     * This value is valid only for BlockParser.Open. BlockIndent returns -1 if there is no current line (EOF).
     */
    fun blockIndent(): Int

    /** SetBlockIndent sets an indent width on current line. This value is valid only for BlockParser.Open. */
    fun setBlockIndent(v: Int)

    /** FirstDelimiter returns a first delimiter of the current delimiter list. */
    fun firstDelimiter(): Delimiter?

    /** LastDelimiter returns a last delimiter of the current delimiter list. */
    fun lastDelimiter(): Delimiter?

    /** PushDelimiter appends the given delimiter to the tail of the current delimiter list. */
    fun pushDelimiter(d: Delimiter)

    /** RemoveDelimiter removes the given delimiter from the current delimiter list. */
    fun removeDelimiter(d: Delimiter)

    /** ClearDelimiters clears the current delimiter list. */
    fun clearDelimiters(bottom: Node?)

    /**
     * OpenedBlocks returns a list of nodes that are currently in parsing.
     * The list is the context's own (upstream: a slice that shares its array with the context's): changes are seen by both.
     */
    fun openedBlocks(): ArrayList<Block>

    /** SetOpenedBlocks sets a list of nodes that are currently in parsing. */
    fun setOpenedBlocks(v: ArrayList<Block>)

    /** LastOpenedBlock returns a last node that is currently in parsing, null if there is none (upstream: the zero Block). */
    fun lastOpenedBlock(): Block?

    /** IsInLinkLabel returns true if current position seems to be in link label. */
    fun isInLinkLabel(): Boolean
}

/** The default Context (upstream's parseContext). */
internal class ParseContext(idGenerator: IDGenerator?, internal val hasIDGenerator: Boolean) : Context {
    private val store = arrayOfNulls<Any?>(ContextKeyMax.id + 1)
    internal val idsValue: IDs = IDs(idGenerator ?: DefaultIDGenerator())
    private var linkDefs: HashMap<String, LinkDefinition>? = null
    private var blockOffset = -1
    private var blockIndent = -1
    private var delimiters: Delimiter? = null
    private var lastDelimiter: Delimiter? = null
    private var openedBlocks = ArrayList<Block>()

    internal var inlineParsers: Array<ArrayList<InlineParser>?>? = null
    private var canUseDelimiterFastPathValue = false
    private var canUseDelimiterFastPathSet = false
    private var linkifyScanner: UnsafeScanner? = null

    override fun get(key: ContextKey): Any? = store[key.id]

    override fun computeIfAbsent(key: ContextKey, f: () -> Any): Any {
        var v = store[key.id]
        if (v == null) {
            v = f()
            store[key.id] = v
        }
        return v
    }

    override fun set(key: ContextKey, value: Any?) {
        store[key.id] = value
    }

    override fun ids(): IDs = idsValue

    override fun blockOffset(): Int = blockOffset

    override fun setBlockOffset(v: Int) {
        blockOffset = v
    }

    override fun blockIndent(): Int = blockIndent

    override fun setBlockIndent(v: Int) {
        blockIndent = v
    }

    override fun lastDelimiter(): Delimiter? = lastDelimiter

    override fun firstDelimiter(): Delimiter? = delimiters

    override fun pushDelimiter(d: Delimiter) {
        val l = lastDelimiter
        if (delimiters == null || l == null) {
            delimiters = d
            lastDelimiter = d
        } else {
            lastDelimiter = d
            l.nextDelimiter = d
            d.previousDelimiter = l
        }
    }

    override fun removeDelimiter(d: Delimiter) {
        val prev = d.previousDelimiter
        val next = d.nextDelimiter
        if (prev == null) {
            delimiters = next
        } else {
            prev.nextDelimiter = next
            if (next != null) {
                next.previousDelimiter = prev
            }
        }
        if (next == null) {
            lastDelimiter = prev
        }
        delimiters?.previousDelimiter = null
        lastDelimiter?.nextDelimiter = null
        d.nextDelimiter = null
        d.previousDelimiter = null
        if (d.length != 0) {
            d.toText()
        } else {
            d.parent!!.removeChild(d)
        }
    }

    override fun clearDelimiters(bottom: Node?) {
        if (lastDelimiter == null) return
        val bottomDelim = bottom as? Delimiter
        var c = lastDelimiter
        while (c != null && c !== bottomDelim) {
            val prev = c.previousDelimiter
            removeDelimiter(c)
            c = prev
        }
    }

    override fun addLinkDefinition(ref: LinkDefinition) {
        val key = toLinkReference(ref.label())
        val defs = linkDefs ?: HashMap<String, LinkDefinition>().also { linkDefs = it }
        if (key !in defs) defs[key] = ref
    }

    override fun linkDefinition(label: String): LinkDefinition? = linkDefs?.get(label)

    override fun linkDefinitions(): List<LinkDefinition> {
        val ret = ArrayList<LinkDefinition>()
        val defs = linkDefs ?: return ret
        for (v in defs.values) {
            ret.add(v)
        }
        return ret
    }

    override fun toString(): String {
        val refs = ArrayList<String>()
        val defs = linkDefs
        if (defs != null) {
            for (r in defs.values) {
                refs.add(r.toString())
            }
        }
        return "Context{LinkDefinitions:${refs.joinToString(",")}}"
    }

    override fun openedBlocks(): ArrayList<Block> = openedBlocks

    override fun setOpenedBlocks(v: ArrayList<Block>) {
        openedBlocks = v
    }

    override fun lastOpenedBlock(): Block? {
        val l = openedBlocks.size
        if (l != 0) return openedBlocks[l - 1]
        return null
    }

    override fun isInLinkLabel(): Boolean {
        val s = store[linkLabelStateKey.id] as? LinkLabelStateStack ?: return false
        return s.states.size > 0
    }

    /** The linkify scanner when it is the only space-triggered inline parser (see [canUseDelimiterFastPath]). */
    internal fun linkifyScanner(): UnsafeScanner? = linkifyScanner

    /** Upstream's hasLinkifyPrefixes function, without the closure. */
    internal fun hasLinkifyPrefixes(bs: ByteArray): Boolean = !isInLinkLabel() && linkifyScanner!!.unsafeScan(bs) > 0

    internal fun canUseDelimiterFastPath(): Boolean {
        if (!canUseDelimiterFastPathSet) {
            canUseDelimiterFastPathSet = true
            val spaceParsers = inlineParsers!![' '.code]
            val l = spaceParsers?.size ?: 0
            if (l == 1) {
                val scanner = spaceParsers!![0] as? UnsafeScanner
                if (scanner != null) {
                    canUseDelimiterFastPathValue = true
                    linkifyScanner = scanner
                }
            }
            if (l == 0) {
                canUseDelimiterFastPathValue = true
            }
        }
        return canUseDelimiterFastPathValue
    }
}

/** An inline parser that can tell how long a prefix of the given bytes it would take (upstream: `interface{ UnsafeScan([]byte) int }`, the linkify parser). */
interface UnsafeScanner {
    fun unsafeScan(b: ByteArray): Int
}

class ContextConfig {
    internal var idGenerator: IDGenerator? = null
}

/** A ContextOption is an interface for options that can be passed to NewContext. */
interface ContextOption {
    fun setContextOption(c: ContextConfig)
}

/** NewContext returns a new Context. By default, a new IDs with the default IDGenerator is used. */
fun newContext(vararg opts: ContextOption): Context {
    val cc = ContextConfig()
    for (opt in opts) {
        opt.setContextOption(cc)
    }
    val g = cc.idGenerator
    return ParseContext(g, g != null)
}

/** State represents parser's state. State is designed to use as a bit flag. */
value class State(val bits: Int) {
    infix fun or(other: State): State = State(bits or other.bits)

    /** `state&flag != 0` */
    infix fun has(flag: State): Boolean = bits and flag.bits != 0
}

/** None is the zero value of [State], indicating that no flags are set. */
val None = State(0)

/** Continue indicates parser can continue parsing. */
val Continue = State(2)

/** Close indicates parser cannot parse anymore. */
val Close = State(4)

/** HasChildren indicates parser may have child blocks. */
val HasChildren = State(8)

/** NoChildren indicates parser does not have child blocks. */
val NoChildren = State(16)

/** RequireParagraph indicates parser requires that the last node must be a paragraph and is not converted to other nodes by ParagraphTransformers. */
val RequireParagraph = State(32)

/** A Config struct is a data structure that holds configuration of the Parser. */
class Config {
    /** IDGenerator is a custom IDGenerator for element id generation. */
    var idGenerator: IDGenerator? = null

    /** EscapedSpace indicates that a '\' escaped half-space(0x20) should not trigger parsers. */
    var escapedSpace = false

    /** Attribute indicates that custom attributes are enabled. */
    var attribute = false

    /** ParseDelimiterFunc is a custom function for parsing delimiters. */
    var parseDelimiterFunc: ParseDelimiterFunc? = null

    internal var withoutDefaultParsers = false
    internal var autoHeadingID = false
    internal val blockParsers = ArrayList<PrioritizedValue<BlockParser>>()
    internal val inlineParsers = ArrayList<PrioritizedValue<InlineParser>>()
    internal val paragraphTransformers = ArrayList<PrioritizedValue<ParagraphTransformer>>()
    internal val astTransformers = ArrayList<PrioritizedValue<ASTTransformer>>()
    internal val extensions = ArrayList<Extension>()

    /** `thisConfig := *cfg`: a copy with copies of the lists. */
    internal fun copy(): Config {
        val c = Config()
        c.idGenerator = idGenerator
        c.escapedSpace = escapedSpace
        c.attribute = attribute
        c.parseDelimiterFunc = parseDelimiterFunc
        c.withoutDefaultParsers = withoutDefaultParsers
        c.autoHeadingID = autoHeadingID
        c.blockParsers.addAll(blockParsers)
        c.inlineParsers.addAll(inlineParsers)
        c.paragraphTransformers.addAll(paragraphTransformers)
        c.astTransformers.addAll(astTransformers)
        c.extensions.addAll(extensions)
        return c
    }
}

/** An Option interface is a functional option type for the Parser. */
fun interface Option {
    fun setParserOption(c: Config)
}

/** The option of [withAttribute]: a parser Option and a HeadingOption. */
class WithAttributeOption internal constructor() : Option, HeadingOption {
    override fun setParserOption(c: Config) {
        c.attribute = true
    }

    override fun setHeadingOption(p: HeadingConfig) {
        p.attribute = true
    }
}

/** WithAttribute is a functional option that enables custom attributes. It can be used as a parser Option and a HeadingOption. */
fun withAttribute(): WithAttributeOption = WithAttributeOption()

/** WithDefaultParsers is a functional option that indicates whether default parsers should be used. */
fun withDefaultParsers(v: Boolean): Option = Option { c -> c.withoutDefaultParsers = !v }

/** WithExtensions is a functional option that allows you to add extensions to the parser. */
fun withExtensions(vararg ext: Extension): Option = Option { c ->
    for (e in ext) {
        c.extensions.add(e)
    }
}

/** The option of [withParseDelimiterFunc]: a parser Option and an EmphasisOption. */
class WithParseDelimiterFuncOption internal constructor(private val f: ParseDelimiterFunc) : Option, EmphasisOption {
    override fun setParserOption(c: Config) {
        c.parseDelimiterFunc = f
    }

    override fun setEmphasisOption(p: EmphasisConfig) {
        p.f = f
    }
}

/** WithParseDelimiterFunc is a functional option that allows you to set a custom function for parsing delimiters. */
fun withParseDelimiterFunc(f: ParseDelimiterFunc): WithParseDelimiterFuncOption = WithParseDelimiterFuncOption(f)

/**
 * ConsumeText is a special AST node that represents a text length (upstream's unexported `consumeText`, an int).
 *
 * If an inline parser returns a ConsumeText, the parser is considered as successful. Core parser will merge or append the text.
 * This is used to avoid creating a new text node for performance reasons.
 */
internal class ConsumeText(val textLength: Int) : NodeBase() {
    override val kind: NodeKind get() = KindText

    override fun pos(): Int = -1

    override fun setPos(v: Int) {}

    override fun dump(source: ByteArray): NodeDump = NodeDump(this, null)
}

/** Nil is a special AST node that represents an empty node. If a parser returns Nil, the parser is considered as successful but does not add any node to the AST tree. */
val Nil: Node = ConsumeText(0)


/** ParseOption is a functional option type for the Parse method. */
typealias ParseOption = (ParseConfig) -> Unit

class ParseConfig {
    internal var context: Context? = null
    internal var doPP = false
    internal var ppOpts: Array<out PrettyPrintOption> = emptyArray()
}

/** WithContext is a functional option that sets a custom Context for the Parse method. */
fun withContext(ctx: Context): ParseOption = { c -> c.context = ctx }

/** WithPrettyPrint is a functional option that prints the AST tree to stdout for debugging purposes. */
fun withPrettyPrint(vararg opts: PrettyPrintOption): ParseOption = { c ->
    c.doPP = true
    c.ppOpts = opts
}

/** A Parser interface parses Markdown text into AST nodes. */
interface Parser {
    /** Parse parses the given Markdown text into AST nodes. */
    fun parse(source: ByteArray, vararg opts: ParseOption): Node

    /** ParseStringSource is a helper function that parses a string source into AST nodes using the given parser. */
    fun parseStringSource(source: String, vararg opts: ParseOption): Node
}

/** A BlockParser interface parses a block level element like Paragraph, List, Blockquote etc. */
interface BlockParser {
    /**
     * Trigger returns a list of characters that triggers the Open method of this parser.
     * If Trigger returns null, Open will be called with any lines.
     */
    fun trigger(): ByteArray?

    /**
     * Open parses the current line and returns a result of parsing.
     *
     * Open must not parse beyond the current line. If Open has been able to parse the current line, Open must advance a reader
     * position by consumed byte length.
     *
     * If Open has not been able to parse the current line, Open returns null (upstream: `(nil, NoChildren)`). If Open has been able
     * to parse the current line, Open returns a new Block node and HasChildren or NoChildren.
     */
    fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>?

    /**
     * Continue (a Kotlin keyword, so `continueBlock`) parses the current line and returns a result of parsing.
     *
     * Continue must not parse beyond the current line. If Continue has been able to parse the current line, Continue must advance
     * a reader position by consumed byte length.
     *
     * If Continue has not been able to parse the current line, Continue should returns Close. If Continue has been able to parse the
     * current line, Continue should returns (Continue | NoChildren) or (Continue | HasChildren)
     */
    fun continueBlock(node: Node, reader: Reader, pc: Context): State

    /** Close will be called when the parser returns Close. */
    fun close(node: Node, reader: Reader, pc: Context)

    /** CanInterruptParagraph returns true if the parser can interrupt paragraphs, otherwise false. */
    fun canInterruptParagraph(): Boolean

    /** CanAcceptIndentedLine returns true if the parser can open new node when the given line is being indented more than 3 spaces. */
    fun canAcceptIndentedLine(): Boolean
}

/** An InlineParser interface parses an inline level element like CodeSpan, Link etc. */
interface InlineParser {
    /**
     * Trigger returns a list of characters that triggers Parse method of this parser.
     * Trigger characters must be a punctuation or a halfspace. Halfspaces triggers this parser when character is any spaces
     * characters or a head of line
     */
    fun trigger(): ByteArray

    /**
     * Parse parse the given block into an inline node.
     *
     * Parse can parse beyond the current line. If Parse has been able to parse the current line, it must advance a reader position
     * by consumed byte length.
     */
    fun parse(parent: Node, block: Reader, pc: Context): Node?
}

/**
 * An [InlineParser] that tells, cheaply and without side effects, that its [InlineParser.parse] returns null at the reader's
 * position. The inline parsing then skips the call, the save and the restore of the position around it (goktmark's own: linkify
 * is called at every space of the text, and nearly every time there is no link).
 */
internal interface InlineRejecter {
    fun rejects(block: Reader, pc: Context): Boolean
}

/** A CloseBlocker interface is a callback function that will be called when block is closed in the inline parsing. */
interface CloseBlocker {
    /** CloseBlock will be called when a block is closed. */
    fun closeBlock(parent: Node, block: Reader, pc: Context)
}

/** A ParagraphTransformer transforms parsed Paragraph nodes. For example, link references are searched in parsed Paragraphs. */
interface ParagraphTransformer {
    /** Transform transforms the given paragraph. */
    fun transform(node: Paragraph, reader: Reader, pc: Context)
}

/** ASTTransformer transforms entire Markdown document AST tree. */
interface ASTTransformer {
    /** Transform transforms the given AST tree. */
    fun transform(node: Document, reader: Reader, pc: Context)
}

/** A Block struct holds a node and correspond parser pair. */
value class Block(
    /** Node is a BlockNode. */
    val node: Node,
    /** Parser is a BlockParser. */
    val parser: BlockParser,
)

/** WithBlockParsers is a functional option that allow you to add BlockParsers to the parser. */
fun withBlockParsers(vararg bs: PrioritizedValue<BlockParser>): Option = Option { c ->
    for (b in bs) {
        c.blockParsers.add(b)
    }
}

/** WithInlineParsers is a functional option that allow you to add InlineParsers to the parser. */
fun withInlineParsers(vararg bs: PrioritizedValue<InlineParser>): Option = Option { c ->
    for (b in bs) {
        c.inlineParsers.add(b)
    }
}

/** WithParagraphTransformers is a functional option that allow you to add ParagraphTransformers to the parser. */
fun withParagraphTransformers(vararg ps: PrioritizedValue<ParagraphTransformer>): Option = Option { c ->
    for (p in ps) {
        c.paragraphTransformers.add(p)
    }
}

/** WithASTTransformers is a functional option that allow you to add ASTTransformers to the parser. */
fun withASTTransformers(vararg ps: PrioritizedValue<ASTTransformer>): Option = Option { c ->
    for (p in ps) {
        c.astTransformers.add(p)
    }
}

/** WithEscapedSpace is a functional option indicates that a '\' escaped half-space(0x20) should not trigger parsers. */
fun withEscapedSpace(): Option = Option { c -> c.escapedSpace = true }

class WithIDGeneratorOption internal constructor(private val gen: IDGenerator) : Option, ContextOption, IDsOption {
    override fun setParserOption(c: Config) {
        c.idGenerator = gen
    }

    override fun setContextOption(c: ContextConfig) {
        c.idGenerator = gen
    }

    override fun setIDsOption(c: IDsConfig) {
        c.idGenerator = gen
    }
}

/**
 * WithIDGenerator is a functional option that sets a custom IDGenerator for element id generation.
 * It can be used as a parser Option, a parser ContextOption, and a parser IDsOption.
 */
fun withIDGenerator(gen: IDGenerator): WithIDGeneratorOption = WithIDGeneratorOption(gen)

/** New (upstream `parser.New`) returns a new Parser with given options. */
fun newParser(vararg options: Option): Parser {
    val config = Config()
    val cm = newCommonMark()
    for (opt in options) {
        opt.setParserOption(config)
    }
    if (!config.withoutDefaultParsers) {
        for (opt in cm.parserOptions(config)) {
            opt.setParserOption(config)
        }
    }
    // an extension may add extensions: index the growing list as Go's range over a slice does not (it reads the length once)
    val exts = ArrayList(config.extensions)
    for (ext in exts) {
        for (opt in ext.parserOptions(config)) {
            opt.setParserOption(config)
        }
    }
    return ParserImpl(config)
}

private const val PARAGRAPH_CONTINUATION = 1
private const val NEW_BLOCKS_OPENED = 2
private const val NO_BLOCKS_OPENED = 3

private const val LINE_BREAK_HARD = 1
private const val LINE_BREAK_SOFT = 2
private const val LINE_BREAK_VISIBLE = 4

internal const val CHAR_FLAG_PUNCT = 1
internal const val CHAR_FLAG_SPACE = 2

internal val charFlags: IntArray = IntArray(256).also {
    for (i in 0 until 256) {
        val c = i.toByte()
        if (isPunct(c)) {
            it[i] = it[i] or CHAR_FLAG_PUNCT
        }
        if (isSpace(c) && c != '\r'.b && c != '\n'.b) {
            it[i] = it[i] or CHAR_FLAG_SPACE
        }
    }
}

private class ParserImpl(private var config: Config?) : Parser {
    private val blockParsers = arrayOfNulls<ArrayList<BlockParser>>(256)
    private var freeBlockParsers = ArrayList<BlockParser>()
    private val inlineParsers = arrayOfNulls<ArrayList<InlineParser>>(256)
    private val closeBlockers = ArrayList<CloseBlocker>()
    private val paragraphTransformers = ArrayList<ParagraphTransformer>()
    private val astTransformers = ArrayList<ASTTransformer>()
    private var escapedSpace = false
    private var idGenerator: IDGenerator = DefaultIDGenerator()
    private var decoder: Decoder = newDecoder()
    private var initialized = false
    private val triggerable = BooleanArray(256)

    /** For each trigger byte: every inline parser of it is an [InlineRejecter]. */
    private val rejectable = BooleanArray(256)

    /** Upstream's initSync.Do body: the registries from the configuration (not thread-safe: one Parse at a time per parser). */
    private fun init() {
        val config = this.config!!
        val block = arrayOfNulls<ArrayList<BlockParser>>(256)
        val free = ArrayList<BlockParser>()
        config.blockParsers.sortByPriority()
        for (v in config.blockParsers) {
            val bp = v.value
            val tcs = bp.trigger()
            if (tcs == null) {
                free.add(bp)
            } else {
                for (tc in tcs) {
                    (block[tc.u] ?: ArrayList<BlockParser>().also { block[tc.u] = it }).add(bp)
                }
            }
        }
        for (i in 0 until 256) {
            val l = block[i]
            if (l != null) {
                l.addAll(free)
                blockParsers[i] = l
            }
        }
        freeBlockParsers = free

        val inline = arrayOfNulls<ArrayList<InlineParser>>(256)
        val blockers = ArrayList<CloseBlocker>()
        config.inlineParsers.sortByPriority()
        for (v in config.inlineParsers) {
            val ip = v.value
            if (ip is CloseBlocker) {
                blockers.add(ip)
            }
            for (tc in ip.trigger()) {
                (inline[tc.u] ?: ArrayList<InlineParser>().also { inline[tc.u] = it }).add(ip)
            }
        }
        for (i in 0 until 256) {
            val l = inline[i]
            if (l != null) {
                inlineParsers[i] = l
            }
        }
        closeBlockers.addAll(blockers)
        for (c in 0 until 256) {
            val l = inlineParsers[c] ?: continue
            rejectable[c] = l.all { it is InlineRejecter }
        }
        val hasSpaceParser = inlineParsers[' '.code] != null
        for (c in 0 until 256) {
            val flags = charFlags[c]
            if (flags and CHAR_FLAG_PUNCT != 0 && inlineParsers[c] != null) {
                triggerable[c] = true
            } else if (flags and CHAR_FLAG_SPACE != 0 && hasSpaceParser) {
                triggerable[c] = true
            }
        }
        config.paragraphTransformers.sortByPriority()
        for (v in config.paragraphTransformers) {
            paragraphTransformers.add(v.value)
        }
        config.astTransformers.sortByPriority()
        for (v in config.astTransformers) {
            astTransformers.add(v.value)
        }
        escapedSpace = config.escapedSpace
        idGenerator = config.idGenerator ?: DefaultIDGenerator()
        decoder = if (config.escapedSpace) newDecoder(withEscapedSpace()) else newDecoder()
        this.config = null
        initialized = true
    }

    override fun parse(source: ByteArray, vararg opts: ParseOption): Node {
        if (!initialized) {
            init()
        }
        val reader = newReader(source, decoder)
        var pc: Context? = null
        val cfg = ParseConfig()
        if (opts.size > 0) {
            for (opt in opts) {
                opt(cfg)
            }
            val ctx = cfg.context
            if (ctx != null) {
                if (ctx is ParseContext && !ctx.hasIDGenerator) {
                    ctx.idsValue.generator = idGenerator
                }
                pc = ctx
            }
        }
        if (pc == null) {
            pc = ParseContext(idGenerator, true)
        }
        if (pc is ParseContext) {
            pc.inlineParsers = inlineParsers
        }
        val root = Document()
        parseBlocks(root, reader, pc)

        val blockReader = newBlockReader(reader.source(), null, decoder)
        walkBlock(root, blockReader, pc)
        for (at in astTransformers) {
            at.transform(root, reader, pc)
        }
        if (cfg.doPP) {
            val dump = root.dump(reader.source())
            dump.prettyPrint(go.os.stdout, reader.source(), *cfg.ppOpts)
        }
        return root
    }

    override fun parseStringSource(source: String, vararg opts: ParseOption): Node = parse(stringToReadOnlyBytes(source), *opts)

    private fun transformParagraph(node: Paragraph, reader: Reader, pc: Context): Boolean {
        for (pt in paragraphTransformers) {
            pt.transform(node, reader, pc)
            if (node.parent == null) return true
        }
        return false
    }

    private fun closeBlocks(from: Int, to: Int, reader: Reader, pc: Context) {
        val blocks = pc.openedBlocks()
        var i = from
        while (i >= to) {
            val node = blocks[i].node
            blocks[i].parser.close(node, reader, pc)
            if (node is Paragraph && node.parent != null) {
                transformParagraph(node, reader, pc)
            }
            i--
        }
        // blocks[0:to] + blocks[from+1:], in place (upstream's append reuses the array)
        for (k in to..from) {
            blocks.removeAt(to)
        }
        pc.setOpenedBlocks(blocks)
    }

    private fun openBlocks(parentNode: Node, blankLine: Boolean, reader: Reader, pc: Context): Int {
        var parent = parentNode
        var result = NO_BLOCKS_OPENED
        var continuable = false
        var lastBlock = pc.lastOpenedBlock()
        if (lastBlock != null) {
            continuable = isParagraph(lastBlock.node)
        }
        retry@ while (true) {
            val (line, seg) = reader.peekLine()
            val (w, pos) = indentWidth(line ?: EMPTY_LINE, reader.lineOffset())
            if (line == null || line.size == 0) {
                pc.setBlockOffset(-1)
                pc.setBlockIndent(-1)
            } else {
                pc.setBlockOffset(pos)
                pc.setBlockIndent(w)
            }

            if (line == null || line[0] == '\n'.b) break@retry // goto continuable
            var bps = freeBlockParsers
            if (pos < line.size) {
                bps = blockParsers[line[pos].u] ?: freeBlockParsers
            }

            for (bp in bps) {
                if (continuable && result == NO_BLOCKS_OPENED && !bp.canInterruptParagraph()) continue
                if (w > 3 && !bp.canAcceptIndentedLine()) continue
                lastBlock = pc.lastOpenedBlock()
                val last = lastBlock?.node
                val (_, blockPos) = reader.position()
                val (node, state) = bp.open(parent, reader, pc) ?: continue
                node.setPos(blockPos.start + maxOf(pc.blockOffset() - seg.padding, 0))

                // Parser requires last node to be a paragraph.
                // With table extension:
                //
                //     0
                //     -:
                //     -
                //
                // '-' on 3rd line seems a Setext heading because 1st and 2nd lines are being paragraph when the Setext heading
                // parser tries to parse the 3rd line. But 1st line and 2nd line are a table. Thus this paragraph will be
                // transformed by a paragraph transformer. So this text should be converted to a table and an empty list.
                if (state has RequireParagraph) {
                    if (last === parent.lastChild) {
                        // Opened paragraph may be transformed by ParagraphTransformers in closeBlocks().
                        lastBlock!!.parser.close(last!!, reader, pc)
                        val blocks = pc.openedBlocks()
                        blocks.removeAt(blocks.size - 1)
                        pc.setOpenedBlocks(blocks)
                        if (transformParagraph(last as Paragraph, reader, pc)) {
                            // Paragraph has been transformed. So this parser is considered as failing.
                            continuable = false
                            continue@retry
                        }
                    }
                }
                (node as BlockNode).setBlankPreviousLines(blankLine)
                if (last != null && last.parent == null) {
                    val lastPos = pc.openedBlocks().size - 1
                    closeBlocks(lastPos, lastPos, reader, pc)
                }
                parent.appendChild(node)
                result = NEW_BLOCKS_OPENED
                val blocks = pc.openedBlocks()
                blocks.add(Block(node, bp))
                pc.setOpenedBlocks(blocks)
                if (state has HasChildren) {
                    parent = node
                    continue@retry // try child block
                }
                break // no children, can not open more blocks on this line
            }
            break@retry
        }

        // continuable:
        if (result == NO_BLOCKS_OPENED && continuable) {
            val lb = lastBlock!!
            val state = lb.parser.continueBlock(lb.node, reader, pc)
            if (state has Continue) {
                result = PARAGRAPH_CONTINUATION
            }
        }
        return result
    }

    private fun isBlankLine(lvl: Int, prevLineBlank: ArrayList<Boolean>): Boolean {
        if (prevLineBlank.size == 0) return false
        var level = lvl
        if (level >= prevLineBlank.size) {
            level = prevLineBlank.size - 1
        }
        return prevLineBlank[level]
    }

    private fun parseBlocks(parent: Node, reader: Reader, pc: Context) {
        pc.setOpenedBlocks(ArrayList())
        var prevLineBlank = ArrayList<Boolean>()
        var curLineBlank = ArrayList<Boolean>()
        while (true) { // process blocks separated by blank lines
            val (_, _, ok) = reader.skipBlankLines()
            if (!ok) return
            // first, we try to open blocks
            if (openBlocks(parent, true, reader, pc) != NEW_BLOCKS_OPENED) return
            reader.advanceLine()
            prevLineBlank.clear()
            while (true) { // process opened blocks line by line
                val openedBlocks = pc.openedBlocks()
                val l = openedBlocks.size
                if (l == 0) break
                var lastIndex = l - 1
                curLineBlank.clear()
                for (i in 0 until l) {
                    val be = openedBlocks[i]
                    val (line, _) = reader.peekLine()
                    if (line == null) {
                        closeBlocks(lastIndex, 0, reader, pc)
                        reader.advanceLine()
                        return
                    }
                    curLineBlank.add(reader.isBlankLine())
                    // If node is a paragraph, openBlocks determines whether it is continuable. So we do not process paragraphs here.
                    if (!isParagraph(be.node)) {
                        val state = be.parser.continueBlock(be.node, reader, pc)
                        if (state has Continue) {
                            // When current node is a container block and has no children, we try to open new child nodes
                            if (state has HasChildren && i == lastIndex) {
                                val isBlank = isBlankLine(i + 1, prevLineBlank)
                                openBlocks(be.node, isBlank, reader, pc)
                                break
                            }
                            continue
                        }
                    }
                    // current node may be closed or lazy continuation
                    val isBlank = isBlankLine(i, prevLineBlank)
                    var thisParent = parent
                    if (i != 0) {
                        thisParent = openedBlocks[i - 1].node
                    }
                    val lastNode = openedBlocks[lastIndex].node
                    val result = openBlocks(thisParent, isBlank, reader, pc)
                    if (result != PARAGRAPH_CONTINUATION) {
                        // lastNode is a paragraph and was transformed by the paragraph transformers.
                        if (openedBlocks[lastIndex].node !== lastNode) {
                            lastIndex--
                        }
                        closeBlocks(lastIndex, i, reader, pc)
                    }
                    break
                }

                reader.advanceLine()
                val t = prevLineBlank
                prevLineBlank = curLineBlank
                curLineBlank = t
            }
        }
    }

    private fun walkBlock(block: Node, blockReader: BlockReader, pc: Context) {
        var c = block.firstChild
        while (c != null) {
            walkBlock(c, blockReader, pc)
            c = c.nextSibling
        }
        parseBlock(blockReader, block, pc)
    }

    private fun parseBlock(block: BlockReader, parent: Node, pc: Context) {
        val parentBlock = parent as BlockNode
        if (parentBlock.sourceLen() == 0) return
        var escaped = false
        val source = block.source()
        val decoder = block.decoder()
        // a block of this module hands its own segments to the reader, as Go shares the slice (no Segment objects)
        val segs = (parentBlock as? BaseBlock)?.sourceList()
        if (segs != null) resetBlockReader(block, segs) else block.reset(parentBlock.source())
        lines@ while (true) {
            val (line, _) = block.peekLine()
            if (line == null || line.size == 0) break
            var lineLength = line.size
            var lineBreakFlags = 0
            if (line[lineLength - 1] == '\n'.b) {
                // end is the length of the line's content, excluding the trailing newline sequence ("\n" or "\r\n").
                var end = lineLength - 1
                if (end > 0 && line[end - 1] == '\r'.b) {
                    end--
                }
                var backslashes = 0
                var k = end - 1
                while (k >= 0 && line[k] == '\\'.b) {
                    backslashes++
                    k--
                }
                if (backslashes % 2 == 1) {
                    // ends with an unescaped backslash: a hard, visible line break.
                    lineLength = end - 1
                    lineBreakFlags = LINE_BREAK_HARD or LINE_BREAK_VISIBLE
                } else if (end > 1 && line[end - 1] == ' '.b && line[end - 2] == ' '.b) {
                    // ends with two or more trailing spaces: a hard line break.
                    lineLength = end - 2
                    lineBreakFlags = LINE_BREAK_HARD
                } else {
                    // See https://spec.commonmark.org/0.30/#soft-line-breaks
                    lineBreakFlags = LINE_BREAK_SOFT
                }
            }

            val (l, firstPosition) = block.position()
            var startPosition = firstPosition
            var n = 0
            for (i in 0 until lineLength) {
                val c = line[i]
                if (c == '\n'.b) break
                if (i == 0 || triggerable[c.u]) {
                    val flags = charFlags[c.u]
                    val isSpace = flags and CHAR_FLAG_SPACE != 0
                    val isPunct = flags and CHAR_FLAG_PUNCT != 0
                    if (isPunct && !escaped || isSpace && (!escaped || !escapedSpace) || i == 0) {
                        var parserChar = c
                        if (isSpace || i == 0 && !isPunct) {
                            parserChar = ' '.b
                        }
                        val ips = inlineParsers[parserChar.u]
                        if (ips != null) {
                            block.advance(n)
                            n = 0
                            val (savedLine, savedPosition) = block.position()
                            if (i != 0) {
                                mergeOrAppendTextSegment(parent, startPosition.between(savedPosition), decoder)
                                startPosition = savedPosition
                            }
                            // parsers that all reject here are not called (upstream calls each and restores the position)
                            if (!rejectable[parserChar.u] || !allReject(ips, block, pc)) {
                                var inlineNode: Node? = null
                                for (ip in ips) {
                                    inlineNode = ip.parse(parent, block, pc)
                                    if (inlineNode != null) {
                                        if (inlineNode.pos() < 0) {
                                            inlineNode.setPos(startPosition.start)
                                        }
                                        break
                                    }
                                    block.setPosition(savedLine, savedPosition)
                                }
                                if (inlineNode != null) {
                                    if (inlineNode is ConsumeText) {
                                        val tl = inlineNode.textLength
                                        if (tl != 0) {
                                            val (_, seg) = block.position()
                                            block.advance(tl)
                                            mergeOrAppendTextSegment(parent, seg.withStop(seg.start + tl), decoder)
                                        }
                                    } else {
                                        parent.appendChild(inlineNode)
                                    }
                                    continue@lines // goto retry
                                }
                            }
                        }
                    }
                }
                if (escaped) {
                    escaped = false
                    n++
                    continue
                }

                if (c == '\\'.b) {
                    escaped = true
                    n++
                    continue
                }

                escaped = false
                n++
            }
            if (n != 0) {
                block.advance(n)
            }
            val (currentL, currentPosition) = block.position()
            if (l != currentL) continue
            val diff = startPosition.between(currentPosition)
            if (lineBreakFlags and (LINE_BREAK_HARD or LINE_BREAK_VISIBLE) == LINE_BREAK_HARD or LINE_BREAK_VISIBLE) {
                mergeOrAppendTextSegment(parent, diff, decoder)
            } else {
                mergeOrAppendTextSegment(parent, diff.trimRightSpace(source), decoder)
            }
            val t = parent.lastChild as Text
            t.setSoftLineBreak(lineBreakFlags and LINE_BREAK_SOFT != 0)
            t.setHardLineBreak(lineBreakFlags and LINE_BREAK_HARD != 0)
            block.advanceLine()
        }

        processDelimiters(null, pc)
        for (ip in closeBlockers) {
            ip.closeBlock(parent, block, pc)
        }
    }
}

private val EMPTY_LINE = ByteArray(0)



/** Extension is an interface that represents an extension for the parser. */
interface Extension {
    /** ParserOptions returns a list of parser options to be applied to the parser. */
    fun parserOptions(cfg: Config): List<Option>
}

private class CommonMarkExtension(private val opts: Array<out Option>) : Extension {
    override fun parserOptions(cfg: Config): List<Option> {
        var c = cfg
        if (opts.size != 0) {
            val thisConfig = cfg.copy()
            for (opt in opts) {
                opt.setParserOption(thisConfig)
            }
            c = thisConfig
        }

        val hs = buildList<HeadingOption> {
            if (c.attribute) add(withAttribute())
            if (c.autoHeadingID) add(withAutoHeadingID())
        }.toTypedArray()
        val eopts = buildList<EmphasisOption> { c.parseDelimiterFunc?.let { add(withParseDelimiterFunc(it)) } }
        return listOf(
            withBlockParsers(
                prioritized(newSetextHeadingParser(*hs), 100),
                prioritized(newThematicBreakParser(), 200),
                prioritized(newListParser(), 300),
                prioritized(newListItemParser(), 400),
                prioritized(newCodeBlockParser(), 500),
                prioritized(newATXHeadingParser(*hs), 600),
                prioritized(newFencedCodeBlockParser(), 700),
                prioritized(newBlockquoteParser(), 800),
                prioritized(newHTMLBlockParser(), 900),
                prioritized(newParagraphParser(), 1000),
            ),
            withInlineParsers(
                prioritized(newCodeSpanParser(), 100),
                prioritized(newLinkParser(), 200),
                prioritized(newAutoLinkParser(), 300),
                prioritized(newRawHTMLParser(), 400),
                prioritized(newEmphasisParser(*eopts.toTypedArray()), 500),
            ),
            withParagraphTransformers(
                prioritized(LinkReferenceParagraphTransformer, 100),
            ),
        )
    }
}

/**
 * NewCommonMark returns a new CommonMark extension.
 *
 * This extension adds default block parsers, inline parsers, and paragraph transformers to the parser.
 *
 * Block parsers: SetextHeadingParser 100, ThematicBreakParser 200, ListParser 300, ListItemParser 400, CodeBlockParser 500,
 * ATXHeadingParser 600, FencedCodeBlockParser 700, BlockquoteParser 800, HTMLBlockParser 900, ParagraphParser 1000.
 *
 * Inline parsers: CodeSpanParser 100, LinkParser 200, AutoLinkParser 300, RawHTMLParser 400, EmphasisParser 500.
 *
 * Paragraph transformers: LinkReferenceParagraphTransformer 100.
 */
fun newCommonMark(vararg opts: Option): Extension = CommonMarkExtension(opts)

private fun mergeOrAppendTextSegment(parent: Node, s: Segment, decoder: Decoder) {
    val last = parent.lastChild
    if (last is Text && !last.value.isOwned() && last.value.index().stop == s.start && !last.softLineBreak()) {
        last.value = last.value.withStop(s.stop)
    } else {
        parent.appendChild(Text(newSingleLineValueFromSegment(s, decoder)))
    }
}

/** True if every parser of [ips] (all of them [InlineRejecter]s) rejects the reader's position. */
private fun allReject(ips: List<InlineParser>, block: Reader, pc: Context): Boolean {
    for (ip in ips) {
        if (!(ip as InlineRejecter).rejects(block, pc)) return false
    }
    return true
}

/** A position cache of the list parser (upstream's posCache). */
internal class PosCache {
    var pos = 0
}

