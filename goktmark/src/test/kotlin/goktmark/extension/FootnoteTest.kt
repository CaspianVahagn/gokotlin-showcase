// Port of footnote_test.go.
package goktmark.extension

import go.bytes.Buffer
import go.testing.T
import goktmark.ast.Document
import goktmark.parser.ASTTransformer
import goktmark.parser.Context
import goktmark.parser.newParser
import goktmark.parser.withASTTransformers
import goktmark.parser.withExtensions
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withUnsafe
import goktmark.testutil.MarkdownTestCase
import goktmark.testutil.MarkdownTestCaseOptions
import goktmark.testutil.doTestCase
import goktmark.testutil.doTestCaseFile
import goktmark.testutil.newMarkdownToStringFunc
import goktmark.text.Reader
import goktmark.util.PrioritizedValue
import kotlin.test.Test

@Test
fun footnote(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newFootnoteParser())),
        newRenderer(withUnsafe(), goktmark.renderer.html.withExtensions(newFootnoteHTMLRenderer())),
    )
    doTestCaseFile(markdown, EXT_TESTDATA + "footnote.txt", t)
}

private class FootnoteID : ASTTransformer {
    override fun transform(node: Document, reader: Reader, pc: Context) {
        node.metadata()["footnote-prefix"] = "article12-"
    }
}

private const val FOOTNOTE_OPTIONS_MARKDOWN = """That's some text with a footnote.[^1]

Same footnote.[^1]

Another one.[^2]

[^1]: And that's the footnote.
[^2]: Another footnote.
"""

private const val FOOTNOTE_OPTIONS_EXPECTED = """<p>That's some text with a footnote.<sup id="article12-fnref:1"><a href="#article12-fn:1" class="link-class" title="link-title-2-1" role="doc-noteref">1</a></sup></p>
<p>Same footnote.<sup id="article12-fnref1:1"><a href="#article12-fn:1" class="link-class" title="link-title-2-1" role="doc-noteref">1</a></sup></p>
<p>Another one.<sup id="article12-fnref:2"><a href="#article12-fn:2" class="link-class" title="link-title-1-2" role="doc-noteref">2</a></sup></p>
<div class="footnotes" role="doc-endnotes">
<hr>
<ol>
<li id="article12-fn:1">
<p>And that's the footnote.&#160;<a href="#article12-fnref:1" class="backlink-class" title="backlink-title" role="doc-backlink">^</a>&#160;<a href="#article12-fnref1:1" class="backlink-class" title="backlink-title" role="doc-backlink">^</a></p>
</li>
<li id="article12-fn:2">
<p>Another footnote.&#160;<a href="#article12-fnref:2" class="backlink-class" title="backlink-title" role="doc-backlink">^</a></p>
</li>
</ol>
</div>"""

@Test
fun footnoteOptions(t: T) {
    var markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newFootnoteParser())),
        newRenderer(
            withUnsafe(),
            goktmark.renderer.html.withExtensions(
                newFootnoteHTMLRenderer(
                    withIDPrefix("article12-"),
                    withLinkClass("link-class"),
                    withBacklinkClass("backlink-class"),
                    withLinkTitle("link-title-%%-^^"),
                    withBacklinkTitle("backlink-title"),
                    withBacklinkHTML("^"),
                ),
            ),
        ),
    )
    doTestCase(
        markdown,
        MarkdownTestCase(1, "Footnote with options", MarkdownTestCaseOptions(), FOOTNOTE_OPTIONS_MARKDOWN, FOOTNOTE_OPTIONS_EXPECTED),
        t,
    )

    markdown = newMarkdownToStringFunc(
        newParser(
            withASTTransformers(PrioritizedValue<ASTTransformer>(FootnoteID(), 100)),
            withExtensions(newFootnoteParser()),
        ),
        newRenderer(
            withUnsafe(),
            goktmark.renderer.html.withExtensions(
                newFootnoteHTMLRenderer(
                    withIDPrefixFunction { n ->
                        val v = n.ownerDocument()?.metadata()?.get("footnote-prefix")
                        if (v != null) (v as String).encodeToByteArray() else null
                    },
                    withLinkClass("link-class"),
                    withBacklinkClass("backlink-class"),
                    withLinkTitle("link-title-%%-^^"),
                    withBacklinkTitle("backlink-title"),
                    withBacklinkHTML("^"),
                ),
            ),
        ),
    )
    doTestCase(
        markdown,
        MarkdownTestCase(2, "Footnote with an id prefix function", MarkdownTestCaseOptions(), FOOTNOTE_OPTIONS_MARKDOWN, FOOTNOTE_OPTIONS_EXPECTED),
        t,
    )
}

@Test
fun footnoteRenderSubtree(t: T) {
    val p = newParser(withExtensions(newFootnoteParser()))
    val r = newRenderer(goktmark.renderer.html.withExtensions(newFootnoteHTMLRenderer(withLinkTitle("link-title-%%-^^"))))
    val source = "A[^1] and B[^1].\n\nMore text.\n\n[^1]: Note.\n".encodeToByteArray()
    val doc = p.parse(source)

    val buf = Buffer()
    r.render(buf, source, doc.firstChild!!)
    val expected = "<p>A<sup id=\"fnref:1\"><a href=\"#fn:1\" class=\"footnote-ref\" title=\"link-title-2-1\" role=\"doc-noteref\">1</a></sup> " +
        "and B<sup id=\"fnref1:1\"><a href=\"#fn:1\" class=\"footnote-ref\" title=\"link-title-2-1\" role=\"doc-noteref\">1</a></sup>.</p>" + "\n"
    if (buf.string() != expected) {
        t.errorf("expected:\n%s\ngot:\n%s", expected, buf.string())
    }
}
