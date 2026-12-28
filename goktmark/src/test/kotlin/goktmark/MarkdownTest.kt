// The configuration DSL (Markdown.kt, goktmark's own): every setting builds the parser and renderer that upstream's options build.
package goktmark

import go.testing.T
import gokotlin.testing.subtest
import goktmark.ast.Node
import goktmark.ast.NodeKind
import goktmark.extension.TableCellAlignStyle
import goktmark.extension.TypographicSubstitutions
import goktmark.extension.EmDash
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
import goktmark.extension.withAllowedProtocols
import goktmark.extension.withBacklinkClass
import goktmark.extension.withBacklinkHTML
import goktmark.extension.withBacklinkTitle
import goktmark.extension.withIDPrefix
import goktmark.extension.withLinkClass
import goktmark.extension.withLinkTitle
import goktmark.extension.withTableCellAlignMethod
import goktmark.extension.withTypographicSubstitutions
import goktmark.parser.IDGenerator
import goktmark.parser.newParser
import goktmark.parser.withAttribute
import goktmark.parser.withAutoHeadingID
import goktmark.parser.withEscapedSpace
import goktmark.parser.withExtensions
import goktmark.parser.withIDGenerator
import goktmark.renderer.html.CSSText3LineBreakStrategy
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withHardWraps
import goktmark.renderer.html.withLineBreakStrategy
import goktmark.renderer.html.withUnsafe
import goktmark.renderer.html.withXHTML
import goktmark.testutil.MarkdownToStringFunc
import goktmark.testutil.newMarkdownToStringFunc
import goktmark.testutil.readTestCaseFile
import kotlin.test.Test

private class CountingIDGenerator : IDGenerator {
    override fun generate(value: ByteArray, kind: NodeKind): ByteArray = "h${value.size}".toByteArray()
}

/** One configuration, written with the DSL and with upstream's options. */
private class DslCase(val name: String, val dsl: Markdown, val options: MarkdownToStringFunc)

private val DSL_FIXTURES = listOf(
    "definition_list", "footnote", "linkify", "strikethrough", "table", "tasklist", "typographer",
)

@Test
fun dslBuildsTheOptionsConfiguration(t: T) {
    // the spec examples, the extension fixtures and a few lines that only the settings below change
    val inputs = readSpec().map { it.markdown } +
        DSL_FIXTURES.flatMap { name -> readTestCaseFile(TESTDATA + "extension/$name.txt").map { it.markdown } } +
        listOf("# A {#x}\n\nfoo\\ bar---baz\n\n漢字\n漢字\n\n| a | b |\n|:-|-:|\n| 1 | 2 |\n\nhttp://x.y ftp://z.w\n")
    val subs: TypographicSubstitutions = mapOf(EmDash to "&#8212;")
    val cases = listOf(
        DslCase("default", markdown(), newMarkdownToStringFunc(newParser(), newRenderer())),
        DslCase(
            "every CLI flag",
            markdown {
                parser {
                    attribute = true
                    autoHeadingID = true
                }
                html {
                    unsafe = true
                    xhtml = true
                    hardWraps = true
                }
                gfm()
                footnote()
                definitionList()
                typographer()
            },
            newMarkdownToStringFunc(
                newParser(
                    withAttribute(),
                    withAutoHeadingID(),
                    withExtensions(newGFMParser()),
                    withExtensions(newFootnoteParser()),
                    withExtensions(newDefinitionListParser()),
                    withExtensions(newTypographerParser()),
                ),
                newRenderer(
                    withUnsafe(),
                    withXHTML(),
                    withHardWraps(),
                    goktmark.renderer.html.withExtensions(newGFMHTMLRenderer()),
                    goktmark.renderer.html.withExtensions(newFootnoteHTMLRenderer()),
                    goktmark.renderer.html.withExtensions(newDefinitionListHTMLRenderer()),
                ),
            ),
        ),
        DslCase(
            "single extensions with settings",
            markdown {
                parser {
                    escapedSpace = true
                    autoHeadingID = true
                    idGenerator = CountingIDGenerator()
                }
                html { lineBreakStrategy = CSSText3LineBreakStrategy }
                table(alignMethod = TableCellAlignStyle)
                strikethrough()
                linkify(withAllowedProtocols(listOf("ftp:")))
                taskList()
                footnote {
                    idPrefix = "doc-"
                    linkTitle = "to %v"
                    backlinkTitle = "back"
                    linkClass = "fn"
                    backlinkClass = "fnback"
                    backlinkHTML = "^"
                }
                definitionList(attribute = true)
                typographer(withTypographicSubstitutions(subs))
            },
            newMarkdownToStringFunc(
                newParser(
                    withEscapedSpace(),
                    withAutoHeadingID(),
                    withIDGenerator(CountingIDGenerator()),
                    withExtensions(newTableParser()),
                    withExtensions(newStrikethroughParser()),
                    withExtensions(newLinkifyParser(withAllowedProtocols(listOf("ftp:")))),
                    withExtensions(newTaskListItemParser()),
                    withExtensions(newFootnoteParser()),
                    withExtensions(newDefinitionListParser(goktmark.extension.withAttribute())),
                    withExtensions(newTypographerParser(withTypographicSubstitutions(subs))),
                ),
                newRenderer(
                    withLineBreakStrategy(CSSText3LineBreakStrategy),
                    goktmark.renderer.html.withExtensions(newTableHTMLRenderer(withTableCellAlignMethod(TableCellAlignStyle))),
                    goktmark.renderer.html.withExtensions(newStrikethroughHTMLRenderer()),
                    goktmark.renderer.html.withExtensions(newTaskListItemHTMLRenderer()),
                    goktmark.renderer.html.withExtensions(
                        newFootnoteHTMLRenderer(
                            withIDPrefix("doc-"),
                            withLinkTitle("to %v"),
                            withBacklinkTitle("back"),
                            withLinkClass("fn"),
                            withBacklinkClass("fnback"),
                            withBacklinkHTML("^"),
                        ),
                    ),
                    goktmark.renderer.html.withExtensions(newDefinitionListHTMLRenderer()),
                ),
            ),
        ),
    )
    for (c in cases) {
        t.subtest(c.name) { st ->
            val dsl = c.dsl.toStringFunc()
            var differ = 0
            for (source in inputs) {
                val got = dsl(source)
                val want = c.options(source)
                if (got != want) {
                    differ++
                    if (differ <= 3) {
                        st.errorf("%q:\ndsl:     %q\noptions: %q", source, got, want)
                    }
                }
            }
            st.logf("%d inputs, %d differ", inputs.size, differ)
        }
    }
}

/** A footnote id prefix per document through the DSL's function setting. */
@Test
fun dslFootnoteIDPrefixFunction(t: T) {
    val md = markdown {
        footnote { idPrefixFunction = { _: Node -> "x-".toByteArray() } }
    }
    val out = md.toStringFunc()("a[^1]\n\n[^1]: b\n")
    if (!out.contains("id=\"x-fnref:1\"")) {
        t.errorf("id prefix function not applied:\n%s", out)
    }
}
