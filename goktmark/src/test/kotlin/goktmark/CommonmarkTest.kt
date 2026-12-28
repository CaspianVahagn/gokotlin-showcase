// Port of commonmark_test.go: the CommonMark spec examples (testdata/spec.json), rendered with WithXHTML and WithUnsafe.
package goktmark

import go.testing.T
import gokotlin.GoTags
import gokotlin.json.decodeJson
import goktmark.parser.LinkReferenceParagraphTransformer
import goktmark.parser.newATXHeadingParser
import goktmark.parser.newBlockquoteParser
import goktmark.parser.newCodeBlockParser
import goktmark.parser.newFencedCodeBlockParser
import goktmark.parser.newHTMLBlockParser
import goktmark.parser.newListItemParser
import goktmark.parser.newListParser
import goktmark.parser.newParagraphParser
import goktmark.parser.newSetextHeadingParser
import goktmark.parser.newThematicBreakParser
import goktmark.parser.withBlockParsers
import goktmark.parser.withParagraphTransformers
import goktmark.testutil.MarkdownToStringFunc
import goktmark.testutil.newMarkdownToStringFunc
import goktmark.util.prioritized
import kotlin.test.Test

@GoTags("json")
class SpecCase(var markdown: String = "", var html: String = "", var example: Int = 0, var section: String = "")

@GoTags("json")
class BlockCase(var example: Int = 0, var html: String = "")

internal const val TESTDATA = "../../testdata/"

internal fun readSpec(): List<SpecCase> = go.os.readFile(TESTDATA + "spec.json").decodeJson(listOf<SpecCase>())

/** The converter of upstream's testutil for this configuration (the root tests' bridge from the DSL to the fixtures). */
internal fun Markdown.toStringFunc(): MarkdownToStringFunc = newMarkdownToStringFunc(parser, renderer)

/** The spec examples with WithXHTML and WithUnsafe and the given parser settings. */
private inline fun convertAll(cases: List<SpecCase>, parserSettings: ParserSettings.() -> Unit = {}): List<String> {
    val convert = markdown {
        parser(parserSettings)
        html {
            xhtml = true
            unsafe = true
        }
    }.toStringFunc()
    return cases.map { convert(it.markdown) }
}

/**
 * The spec harness: every example, compared byte for byte (upstream's DoTestCase trims spaces first), and one line
 * `section: pass/total` per section in the order of the spec (`go test -v`).
 */
@Test
fun spec(t: T) {
    val cases = readSpec()
    val out = convertAll(cases)
    val pass = HashMap<String, Int>()
    val total = HashMap<String, Int>()
    cases.forEachIndexed { i, c ->
        total[c.section] = (total[c.section] ?: 0) + 1
        if (out[i] == c.html) {
            pass[c.section] = (pass[c.section] ?: 0) + 1
        } else {
            t.errorf("example %d (%s):\nmarkdown: %q\nexpected: %q\nactual:   %q", c.example, c.section, c.markdown, c.html, out[i])
        }
    }
    for (s in cases.map { it.section }.distinct()) {
        t.log("$s: ${pass[s] ?: 0}/${total[s]}")
    }
    t.log("spec: ${cases.indices.count { out[it] == cases[it].html }}/${cases.size}")
}

/**
 * The block structure on its own: with only the block parsers (no inline parsers), the output
 * of every example equals upstream's (testdata/spec-blocks.json, written by tools/blockspec with the same configuration).
 */
@Test
fun specBlocks(t: T) {
    val cases = readSpec()
    val blocks = go.os.readFile(TESTDATA + "spec-blocks.json").decodeJson(listOf<BlockCase>())
    val out = convertAll(cases) {
        defaultParsers = false
        option(
            withBlockParsers(
                prioritized(newSetextHeadingParser(), 100),
                prioritized(newThematicBreakParser(), 200),
                prioritized(newListParser(), 300),
                prioritized(newListItemParser(), 400),
                prioritized(newCodeBlockParser(), 500),
                prioritized(newATXHeadingParser(), 600),
                prioritized(newFencedCodeBlockParser(), 700),
                prioritized(newBlockquoteParser(), 800),
                prioritized(newHTMLBlockParser(), 900),
                prioritized(newParagraphParser(), 1000),
            ),
            withParagraphTransformers(prioritized(LinkReferenceParagraphTransformer, 100)),
        )
    }
    var same = 0
    for (i in 0 until cases.size) {
        val c = cases[i]
        if (blocks[i].example != c.example) {
            t.fatalf("spec-blocks.json is out of order at %d", i)
        }
        if (out[i] == blocks[i].html) {
            same++
        } else {
            t.errorf("example %d (%s):\nmarkdown: %q\nupstream: %q\nport:     %q", c.example, c.section, c.markdown, blocks[i].html, out[i])
        }
    }
    t.log("block structure identical to upstream: $same/${cases.size}")
}
