package goktmark.extension

import goktmark.ast.Node
import goktmark.ast.Text
import goktmark.parser.Config
import goktmark.parser.Context
import goktmark.parser.Extension
import goktmark.parser.InlineParser
import goktmark.parser.Option
import goktmark.parser.isLeftFlankingDelimiterRun
import goktmark.parser.isRightFlankingDelimiterRun
import goktmark.parser.newContextKey
import goktmark.parser.withInlineParsers
import goktmark.text.Reader
import goktmark.text.newSingleLineValueFromString
import goktmark.util.PrioritizedValue
import goktmark.util.b
import goktmark.util.isNumeric
import goktmark.util.isPunct
import goktmark.util.isPunctRune
import goktmark.util.isSpace
import goktmark.util.isSpaceRune
import goktmark.util.toRune
import go.unicode.isDigit as unicodeIsDigit
import go.unicode.isLetter as unicodeIsLetter
import go.unicode.isPunct as unicodeIsPunct
import go.unicode.isSpace as unicodeIsSpace

private val uncloseCounterKey = newContextKey()

private class UnclosedCounter {
    var single = 0
    var double = 0
}

private fun getUnclosedCounter(pc: Context): UnclosedCounter {
    var v = pc.get(uncloseCounterKey)
    if (v == null) {
        v = UnclosedCounter()
        pc.set(uncloseCounterKey, v)
    }
    return v as UnclosedCounter
}

/** TypographicPunctuation is a key of the punctuations that can be replaced with typographic entities. */
value class TypographicPunctuation(val id: Int)

/** LeftSingleQuote is ' . */
val LeftSingleQuote = TypographicPunctuation(1)

/** RightSingleQuote is ' . */
val RightSingleQuote = TypographicPunctuation(2)

/** LeftDoubleQuote is " . */
val LeftDoubleQuote = TypographicPunctuation(3)

/** RightDoubleQuote is " . */
val RightDoubleQuote = TypographicPunctuation(4)

/** EnDash is -- . */
val EnDash = TypographicPunctuation(5)

/** EmDash is --- . */
val EmDash = TypographicPunctuation(6)

/** Ellipsis is ... . */
val Ellipsis = TypographicPunctuation(7)

/** LeftAngleQuote is << . */
val LeftAngleQuote = TypographicPunctuation(8)

/** RightAngleQuote is >> . */
val RightAngleQuote = TypographicPunctuation(9)

/** Apostrophe is ' . */
val Apostrophe = TypographicPunctuation(10)

private const val TYPOGRAPHIC_PUNCTUATION_MAX = 11

class TypographerConfig {
    internal var substitutions: Array<String> = newDefaultSubstitutions()
}

private fun newDefaultSubstitutions(): Array<String> {
    val replacements = Array(TYPOGRAPHIC_PUNCTUATION_MAX) { "" }
    replacements[LeftSingleQuote.id] = "&lsquo;"
    replacements[RightSingleQuote.id] = "&rsquo;"
    replacements[LeftDoubleQuote.id] = "&ldquo;"
    replacements[RightDoubleQuote.id] = "&rdquo;"
    replacements[EnDash.id] = "&ndash;"
    replacements[EmDash.id] = "&mdash;"
    replacements[Ellipsis.id] = "&hellip;"
    replacements[LeftAngleQuote.id] = "&laquo;"
    replacements[RightAngleQuote.id] = "&raquo;"
    replacements[Apostrophe.id] = "&rsquo;"
    return replacements
}

/** TypographerParserOption is a functional option for the Typographer parser. */
typealias TypographerParserOption = (TypographerConfig) -> Unit

/** TypographicSubstitutions is a list of the substitutions for the Typographer extension. */
typealias TypographicSubstitutions = Map<TypographicPunctuation, String>

/** WithTypographicSubstitutions is a functional option that specify replacement text for punctuations. */
fun withTypographicSubstitutions(values: TypographicSubstitutions): TypographerParserOption {
    val replacements = newDefaultSubstitutions()
    for ((k, v) in values) {
        replacements[k.id] = v
    }
    return { p -> p.substitutions = replacements }
}

/**
 * Upstream's CloseBlock(node, pc) has two parameters, so it is no parser.CloseBlocker and is never called: the unclosed quote
 * counter lives for the whole document. Kept that way (no closeBlock).
 */
private class TypographerParser(private val config: TypographerConfig) : InlineParser {
    override fun trigger(): ByteArray = byteArrayOf('\''.b, '"'.b, '-'.b, '.'.b, ','.b, '<'.b, '>'.b, '*'.b, '['.b)

    private fun substitution(p: TypographicPunctuation): String = config.substitutions[p.id]

    private fun replace(block: Reader, p: TypographicPunctuation, n: Int): Node {
        val node = Text(newSingleLineValueFromString(substitution(p), block.decoder()))
        block.advance(n)
        return node
    }

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        val (line, _) = block.peekLine()
        if (line == null) return null
        val c = line[0]
        when (c) {
            '-'.b -> {
                if (line.size > 2 && substitution(EmDash).length != 0 && line[1] == '-'.b && line[2] == '-'.b) { // ---
                    return replace(block, EmDash, 3)
                }
                if (line.size > 1 && substitution(EnDash).length != 0 && line[1] == '-'.b) { // --
                    return replace(block, EnDash, 2)
                }
                return null
            }
            '.'.b -> return if (line.size > 2 && substitution(Ellipsis).length != 0 && line[1] == '.'.b && line[2] == '.'.b) { // ...
                replace(block, Ellipsis, 3)
            } else {
                null
            }
            '<'.b -> return if (line.size > 1 && substitution(LeftAngleQuote).length != 0 && line[1] == '<'.b) { // <<
                replace(block, LeftAngleQuote, 2)
            } else {
                null
            }
            '>'.b -> return if (line.size > 1 && substitution(RightAngleQuote).length != 0 && line[1] == '>'.b) { // >>
                replace(block, RightAngleQuote, 2)
            } else {
                null
            }
        }
        if (c == '\''.b || c == '"'.b) {
            val before = block.precedingCharacter()
            var after = ' '
            if (line.size > 1) {
                after = toRune(line, 1)
            }
            val canOpen = isLeftFlankingDelimiterRun(before, after)
            val canClose = isRightFlankingDelimiterRun(before, after)
            if (!canOpen && !canClose) return null
            val counter = getUnclosedCounter(pc)
            if (c == '\''.b) {
                if (substitution(Apostrophe).length != 0) {
                    // Handle decade abbrevations such as '90s
                    if (canOpen && !canClose && line.size > 3 && isNumeric(line[1]) && isNumeric(line[2]) && line[3] == 's'.b) {
                        var afterS = ' '
                        if (line.size > 4) {
                            afterS = toRune(line, 4)
                        }
                        if (line.size == 3 || isSpaceRune(afterS) || isPunctRune(afterS)) return replace(block, Apostrophe, 1)
                    }
                    // special cases: 'twas, 'em, 'net
                    if (line.size > 1 && (unicodeIsPunct(before) || unicodeIsSpace(before)) &&
                        (line[1] == 't'.b || line[1] == 'e'.b || line[1] == 'n'.b || line[1] == 'l'.b)
                    ) {
                        return replace(block, Apostrophe, 1)
                    }
                    // Convert normal apostrophes. This is probably more flexible than necessary but
                    // converts any apostrophe in between two alphanumerics.
                    if (line.size > 1 && (unicodeIsDigit(before) || unicodeIsLetter(before)) && unicodeIsLetter(toRune(line, 1))) {
                        return replace(block, Apostrophe, 1)
                    }
                }
                if (substitution(LeftSingleQuote).length != 0 && canOpen && !canClose) {
                    var nt = LeftSingleQuote
                    // special cases: Alice's, I'm, Don't, You'd
                    if (line.size > 1 && (line[1] == 's'.b || line[1] == 'm'.b || line[1] == 't'.b || line[1] == 'd'.b) &&
                        (line.size < 3 || isPunct(line[2]) || isSpace(line[2]))
                    ) {
                        nt = RightSingleQuote
                    }
                    // special cases: I've, I'll, You're
                    if (line.size > 2 &&
                        ((line[1] == 'v'.b && line[2] == 'e'.b) || (line[1] == 'l'.b && line[2] == 'l'.b) || (line[1] == 'r'.b && line[2] == 'e'.b)) &&
                        (line.size < 4 || isPunct(line[3]) || isSpace(line[3]))
                    ) {
                        nt = RightSingleQuote
                    }
                    if (nt == LeftSingleQuote) {
                        counter.single++
                    }
                    return replace(block, nt, 1)
                }
                if (substitution(RightSingleQuote).length != 0) {
                    // plural possesive and abbreviations: Smiths', doin'
                    if (line.size > 1 && unicodeIsSpace(toRune(line, 0)) ||
                        unicodeIsPunct(toRune(line, 0)) && (line.size > 2 && !unicodeIsDigit(toRune(line, 1)))
                    ) {
                        return replace(block, RightSingleQuote, 1)
                    }
                }
                if (substitution(RightSingleQuote).length != 0 && counter.single > 0) {
                    val isClose = canClose && !canOpen
                    val maybeClose = canClose && canOpen && line.size > 1 && unicodeIsPunct(toRune(line, 1)) &&
                        (line.size == 2 || (line.size > 2 && isPunct(line[2]) || isSpace(line[2])))
                    if (isClose || maybeClose) {
                        val node = replace(block, RightSingleQuote, 1)
                        counter.single--
                        return node
                    }
                }
            }
            if (c == '"'.b) {
                if (substitution(LeftDoubleQuote).length != 0 && canOpen && !canClose) {
                    val node = replace(block, LeftDoubleQuote, 1)
                    counter.double++
                    return node
                }
                if (substitution(RightDoubleQuote).length != 0 && counter.double > 0) {
                    val isClose = canClose && !canOpen
                    val maybeClose = canClose && canOpen && line.size > 1 && unicodeIsPunct(toRune(line, 1)) &&
                        (line.size == 2 || (line.size > 2 && isPunct(line[2]) || isSpace(line[2])))
                    if (isClose || maybeClose) {
                        // special case: "Monitor 21""
                        if (line.size > 1 && line[1] == '"'.b && unicodeIsDigit(before)) return null
                        val node = replace(block, RightDoubleQuote, 1)
                        counter.double--
                        return node
                    }
                }
            }
        }
        return null
    }
}

private class TypographerParserExtension(private val options: Array<out TypographerParserOption>) : Extension {
    override fun parserOptions(cfg: Config): List<Option> {
        val config = TypographerConfig().apply { options.forEach { it(this) } }
        return listOf(withInlineParsers(PrioritizedValue(TypographerParser(config), 9999)))
    }
}

/** NewTypographerParser returns a new parser.Extension that replaces punctuations with typographic entities. */
fun newTypographerParser(vararg opts: TypographerParserOption): Extension = TypographerParserExtension(opts)
