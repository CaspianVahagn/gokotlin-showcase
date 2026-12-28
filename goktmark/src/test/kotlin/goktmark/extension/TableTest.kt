// Port of table_test.go.
package goktmark.extension

import go.testing.T
import goktmark.ast.Document
import goktmark.extension.ast.TableCell
import goktmark.parser.ASTTransformer
import goktmark.parser.Context
import goktmark.parser.newParser
import goktmark.parser.withASTTransformers
import goktmark.parser.withExtensions
import goktmark.renderer.html.Option
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withUnsafe
import goktmark.renderer.html.withXHTML
import goktmark.testutil.MarkdownTestCase
import goktmark.testutil.MarkdownTestCaseOptions
import goktmark.testutil.MarkdownToStringFunc
import goktmark.testutil.doTestCase
import goktmark.testutil.doTestCaseFile
import goktmark.testutil.newMarkdownToStringFunc
import goktmark.text.IdentityDecoder
import goktmark.text.Reader
import goktmark.text.newMultiLineValueFromString
import goktmark.util.PrioritizedValue
import kotlin.test.Test

@Test
fun table(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newTableParser())),
        newRenderer(withUnsafe(), withXHTML(), goktmark.renderer.html.withExtensions(newTableHTMLRenderer())),
    )
    doTestCaseFile(markdown, EXT_TESTDATA + "table.txt", t)
}

private const val ALIGN_MARKDOWN = """
| abc | defghi |
:-: | -----------:
bar | baz
"""

private fun alignExpected(th1: String, th2: String, td1: String, td2: String) = """<table>
<thead>
<tr>
<th$th1>abc</th>
<th$th2>defghi</th>
</tr>
</thead>
<tbody>
<tr>
<td$td1>bar</td>
<td$td2>baz</td>
</tr>
</tbody>
</table>"""

private val ALIGN_ATTRIBUTES = alignExpected(" align=\"center\"", " align=\"right\"", " align=\"center\"", " align=\"right\"")

private val ALIGN_STYLES = alignExpected(
    " style=\"text-align:center\"",
    " style=\"text-align:right\"",
    " style=\"text-align:center\"",
    " style=\"text-align:right\"",
)

private fun tableMarkdown(method: TableCellAlignMethod, xhtml: Boolean): MarkdownToStringFunc {
    val opts = ArrayList<Option>()
    if (xhtml) {
        opts.add(withXHTML())
    }
    opts.add(withUnsafe())
    opts.add(goktmark.renderer.html.withExtensions(newTableHTMLRenderer(withTableCellAlignMethod(method))))
    return newMarkdownToStringFunc(newParser(withExtensions(newTableParser())), newRenderer(*opts.toTypedArray()))
}

private fun alignCase(no: Int, description: String, expected: String) =
    MarkdownTestCase(no, description, MarkdownTestCaseOptions(), ALIGN_MARKDOWN, expected)

@Test
fun tableWithAlignDefault(t: T) {
    doTestCase(
        tableMarkdown(TableCellAlignDefault, true),
        alignCase(1, "Cell with TableCellAlignDefault and XHTML should be rendered as an align attribute", ALIGN_ATTRIBUTES),
        t,
    )
    doTestCase(
        tableMarkdown(TableCellAlignDefault, false),
        alignCase(2, "Cell with TableCellAlignDefault and HTML5 should be rendered as a style attribute", ALIGN_STYLES),
        t,
    )
}

@Test
fun tableWithAlignAttribute(t: T) {
    doTestCase(
        tableMarkdown(TableCellAlignAttribute, true),
        alignCase(1, "Cell with TableCellAlignAttribute and XHTML should be rendered as an align attribute", ALIGN_ATTRIBUTES),
        t,
    )
    doTestCase(
        tableMarkdown(TableCellAlignAttribute, false),
        alignCase(2, "Cell with TableCellAlignAttribute and HTML5 should be rendered as an align attribute", ALIGN_ATTRIBUTES),
        t,
    )
}

private class TableStyleTransformer : ASTTransformer {
    override fun transform(node: Document, reader: Reader, pc: Context) {
        val cell = node.firstChild!!.firstChild!!.firstChild as TableCell
        cell.setAttribute("style", newMultiLineValueFromString("font-size:1em", IdentityDecoder))
    }
}

@Test
fun tableWithAlignStyle(t: T) {
    doTestCase(
        tableMarkdown(TableCellAlignStyle, true),
        alignCase(1, "Cell with TableCellAlignStyle and XHTML should be rendered as a style attribute", ALIGN_STYLES),
        t,
    )
    doTestCase(
        tableMarkdown(TableCellAlignStyle, false),
        alignCase(2, "Cell with TableCellAlignStyle and HTML5 should be rendered as a style attribute", ALIGN_STYLES),
        t,
    )

    val markdown = newMarkdownToStringFunc(
        newParser(
            withASTTransformers(PrioritizedValue<ASTTransformer>(TableStyleTransformer(), 0)),
            withExtensions(newTableParser()),
        ),
        newRenderer(withUnsafe(), goktmark.renderer.html.withExtensions(newTableHTMLRenderer(withTableCellAlignMethod(TableCellAlignStyle)))),
    )
    doTestCase(
        markdown,
        alignCase(
            3,
            "Styled cell should not be broken the style by the alignments",
            alignExpected(
                " style=\"font-size:1em;text-align:center\"",
                " style=\"text-align:right\"",
                " style=\"text-align:center\"",
                " style=\"text-align:right\"",
            ),
        ),
        t,
    )
}

@Test
fun tableWithAlignNone(t: T) {
    doTestCase(
        tableMarkdown(TableCellAlignNone, true),
        alignCase(1, "Cell with TableCellAlignStyle and XHTML should not be rendered", alignExpected("", "", "", "")),
        t,
    )
}

@Test
fun tableFuzzedPanics(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newTableParser())),
        newRenderer(withXHTML(), withUnsafe(), goktmark.renderer.html.withExtensions(newTableHTMLRenderer())),
    )
    doTestCase(
        markdown,
        MarkdownTestCase(
            1,
            "This should not panic",
            MarkdownTestCaseOptions(),
            "* 0\n-|\n\t0",
            """<ul>
<li>
<table>
<thead>
<tr>
<th>0</th>
</tr>
</thead>
<tbody>
<tr>
<td>0</td>
</tr>
</tbody>
</table>
</li>
</ul>""",
        ),
        t,
    )
}
