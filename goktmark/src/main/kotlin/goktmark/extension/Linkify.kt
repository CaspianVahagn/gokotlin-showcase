package goktmark.extension

import goktmark.ast.AutoLink
import goktmark.ast.Node
import goktmark.ast.Text
import goktmark.parser.Config
import goktmark.parser.Context
import goktmark.parser.Extension
import goktmark.parser.InlineParser
import goktmark.parser.InlineRejecter
import goktmark.parser.Option
import goktmark.parser.UnsafeScanner
import goktmark.parser.withInlineParsers
import goktmark.text.IdentityDecoder
import goktmark.text.Reader
import goktmark.text.SingleLineValue
import goktmark.text.newSingleLineValueFromString
import goktmark.util.PrioritizedValue
import goktmark.util.b
import goktmark.util.indexByte
import goktmark.util.isAlphaNumeric
import goktmark.util.isPunct
import goktmark.util.isSpace
import go.regexp.Regexp

class LinkifyConfig {
    internal var allowedProtocols: ArrayList<ByteArray>? = null
    internal var urlRegexp: Regexp? = null
    internal var wwwRegexp: Regexp? = null
    internal var emailRegexp: Regexp? = null
}

/** LinkifyParserOption is a functional option for the Linkify parser. */
typealias LinkifyParserOption = (LinkifyConfig) -> Unit

/** WithAllowedProtocols is a functional option that specify allowed protocols in autolinks. Each protocol must end with ':' like 'http:' . */
fun withAllowedProtocols(value: List<String>): LinkifyParserOption = { p ->
    val protocols = p.allowedProtocols ?: ArrayList<ByteArray>().also { p.allowedProtocols = it }
    for (v in value) {
        protocols.add(v.encodeToByteArray())
    }
}

/** WithURLRegexp is a functional option that specify a pattern of the URL including a protocol. */
fun withURLRegexp(value: Regexp): LinkifyParserOption = { p -> p.urlRegexp = value }

/** WithWWWRegexp is a functional option that specify a pattern of the URL without a protocol. This pattern must start with 'www.' . */
fun withWWWRegexp(value: Regexp): LinkifyParserOption = { p -> p.wwwRegexp = value }

/** WithEmailRegexp is a functional option that specify a pattern of the email address. */
fun withEmailRegexp(value: Regexp): LinkifyParserOption = { p -> p.emailRegexp = value }

private const val LINK_KIND_UNKNOWN = 0
private const val LINK_KIND_URL = 1
private const val LINK_KIND_WWW = 2
private const val LINK_KIND_EMAIL = 3

private val domainWWW = "www.".encodeToByteArray()

private class LinkifyParser(private val config: LinkifyConfig) : InlineParser, UnsafeScanner, InlineRejecter {
    /** The end of the link (or -1) and its kind. */
    fun scan(line: ByteArray, fast: Boolean): Pair<Int, Int> {
        var isEmail = false
        var isWWW = false
        var stop = -1
        var hasProtocol = false
        val protocols = config.allowedProtocols
        if (protocols == null) {
            hasProtocol = hasDefaultProtocols(line)
        } else {
            for (prefix in protocols) {
                if (go.bytes.hasPrefix(line, prefix)) {
                    hasProtocol = true
                    break
                }
            }
        }
        if (hasProtocol) {
            if (fast) return 1 to LINK_KIND_URL
            val re = config.urlRegexp
            stop = if (re == null) scanURL(line, LINK_KIND_URL) else scanRegexp(re, line)
        }

        if (stop < 0 && go.bytes.hasPrefix(line, domainWWW)) {
            if (fast) return 1 to LINK_KIND_WWW
            isWWW = true
            val re = config.wwwRegexp
            stop = if (re == null) scanURL(line, LINK_KIND_WWW) else scanRegexp(re, line)
        }
        if (stop < 0) {
            if (line.size > 0 && isPunct(line[0])) return -1 to LINK_KIND_UNKNOWN
            isEmail = true
            val re = config.emailRegexp
            stop = if (re == null) goktmark.parser.scanEmail(line) else scanRegexp(re, line)
            if (stop < 0) return -1 to LINK_KIND_UNKNOWN
            if (fast) return 1 to LINK_KIND_EMAIL
            val at = indexByte(line, 0, '@'.b)
            var end = stop
            if (indexByte(line.view(0, stop - 1), at, '.'.b) < 0) return -1 to LINK_KIND_UNKNOWN
            val lastChar = line[end - 1]
            if (lastChar == '.'.b) {
                end--
            }
            if (end < line.size) {
                val nextChar = line[end]
                if (nextChar == '-'.b || nextChar == '_'.b) return -1 to LINK_KIND_UNKNOWN
            }
            stop = end
        }
        if (stop < 0) return -1 to LINK_KIND_UNKNOWN
        return when {
            isEmail -> stop to LINK_KIND_EMAIL
            isWWW -> stop to LINK_KIND_WWW
            else -> stop to LINK_KIND_URL
        }
    }

    /**
     * UnsafeScan scans the given line and returns the index of the end of the link if found.
     *
     * This function is aimed to be used only in goldmark's internal code. It may be removed or changed in the future. DO NOT USE.
     */
    override fun unsafeScan(b: ByteArray): Int {
        val (stop, _) = scan(b, true)
        return stop
    }

    // ' ' indicates any white spaces and a line head
    override fun trigger(): ByteArray = byteArrayOf(' '.b, '*'.b, '_'.b, '~'.b, '('.b)

    /** The null results of [parse] before it changes anything: in a link label, at the end, or no link after the trigger. */
    override fun rejects(block: Reader, pc: Context): Boolean {
        if (pc.isInLinkLabel()) return true
        val (line, _) = block.peekLine()
        if (line == null) return true
        val (stop, _) = scan(if (isTrigger(line[0])) line.view(1) else line, false)
        return stop < 0
    }

    private fun isTrigger(c: Byte): Boolean = c == ' '.b || c == '*'.b || c == '_'.b || c == '~'.b || c == '('.b

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        if (pc.isInLinkLabel()) return null
        val (peeked, segment) = block.peekLine()
        var line = peeked ?: return null
        var consumes = 0
        var start = segment.start
        // advance if current position is not a line head.
        if (isTrigger(line[0])) {
            consumes++
            start++
            line = line.view(1)
        }

        val (stop, kind) = scan(line, false)
        if (stop < 0) return null

        if (consumes != 0) {
            parent.appendChild(Text(SingleLineValue(block.decoder(), "", segment.start, segment.start + 1)))
        }
        var opening = 0
        var closing = 0
        for (k in 0 until stop) {
            if (line[k] == '('.b) {
                opening++
            } else if (line[k] == ')'.b) {
                closing++
            }
        }
        var i = stop
        trim@ while (i > 1) {
            when (line[i - 1]) {
                '?'.b, '!'.b, '.'.b, ','.b, ':'.b, '*'.b, '_'.b, '~'.b, '\''.b, '"'.b -> i--
                ')'.b -> {
                    if (closing <= opening) break@trim
                    closing--
                    i--
                }
                ';'.b -> {
                    var j = i - 2
                    while (j > 0) {
                        if (isAlphaNumeric(line[j])) {
                            j--
                            continue
                        }
                        break
                    }
                    if (j == i - 2 || line[j] != '&'.b) break@trim
                    i = j
                }
                else -> break@trim
            }
        }
        consumes += i
        block.advance(consumes)
        val rawVal = SingleLineValue(IdentityDecoder, "", start, start + i)
        val dest: SingleLineValue = when (kind) {
            LINK_KIND_EMAIL -> newSingleLineValueFromString("mailto:" + line.toGoString(0, i), IdentityDecoder)
            LINK_KIND_WWW -> newSingleLineValueFromString("http://" + line.toGoString(0, i), IdentityDecoder)
            else -> rawVal
        }
        return AutoLink(dest, rawVal, rawVal)
    }
}

private class LinkifyParserExtension(private val options: Array<out LinkifyParserOption>) : Extension {
    override fun parserOptions(cfg: Config): List<Option> {
        val config = LinkifyConfig().apply { options.forEach { it(this) } }
        return listOf(withInlineParsers(PrioritizedValue(LinkifyParser(config), 999)))
    }
}

/** NewLinkifyParser returns a new parser.Extension that parses text that seems like a URL. */
fun newLinkifyParser(vararg opts: LinkifyParserOption): Extension = LinkifyParserExtension(opts)

private fun hasDefaultProtocols(bs: ByteArray): Boolean {
    // http:, https:, ftp
    val l = bs.size
    if (l > 0) {
        if (bs[0] == 'h'.b && l > 3 && bs[1] == 't'.b && bs[2] == 't'.b && bs[3] == 'p'.b) {
            if (l > 4) {
                when (bs[4]) {
                    ':'.b -> return true
                    's'.b -> if (l > 5 && bs[5] == ':'.b) return true
                }
            }
        }
        if (bs[0] == 'f'.b && l > 3 && bs[1] == 't'.b && bs[2] == 'p'.b && bs[3] == ':'.b) return true
    }
    return false
}

private val schemeSeparator = "://".encodeToByteArray()

private fun scanProtocolURL(line: ByteArray): Int {
    val i = indexByte(line, 0, ':'.b)
    if (i < 0 || !go.bytes.hasPrefix(line.view(i), schemeSeparator) || goktmark.parser.scanDomain(line.view(i + 3)) == 0) return -1
    return goktmark.parser.scanURL(line)
}

private fun scanWWW(line: ByteArray): Int {
    val n = goktmark.parser.scanDomain(line)
    if (n <= domainWWW.size) return -1
    return n
}

/** Upstream's scanURL(scanner, line); the scanner is chosen by the kind (scanProtocolURL for a URL, scanWWW for www.). */
private fun scanURL(line: ByteArray, kind: Int): Int {
    var stop = if (kind == LINK_KIND_URL) scanProtocolURL(line) else scanWWW(line)
    if (stop > 0) {
        for (i in stop until line.size) {
            if (isSpace(line[i]) || line[i] == '<'.b) break
            stop++
        }
        val i = indexByte(line.view(0, stop), 0, '\\'.b)
        if (i >= 0) {
            stop = i
        }
    }
    return stop
}

private fun scanRegexp(re: Regexp, line: ByteArray): Int {
    val m = re.findSubmatchIndex(line)
    if (m.size > 0 && m[0] == 0) return m[1]
    return -1
}
