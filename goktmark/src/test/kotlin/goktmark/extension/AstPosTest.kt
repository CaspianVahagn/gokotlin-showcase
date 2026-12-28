// Port of ast_test.go (positions of the extension nodes).
package goktmark.extension

import go.testing.T
import goktmark.parser.Parser
import goktmark.parser.newParser
import goktmark.parser.withExtensions
import kotlin.test.Test

private fun newExtensionParser(): Parser = newParser(
    withExtensions(
        newStrikethroughParser(),
        newTableParser(),
        newFootnoteParser(),
        newDefinitionListParser(),
    ),
)

private const val POS_SOURCE = """~~strike~~

| a | b |
|---|---|
| c | d |

[^fn]: footnote

term
: definition

text [^fn] end
"""

@Test
fun inlinePos(t: T) {
    val n = newExtensionParser().parse(POS_SOURCE.encodeToByteArray())
    // Strikethrough starts at the first character of the source
    if (n.firstChild!!.firstChild!!.pos() != 0) {
        t.error("unexpected position for strikethrough")
    }
    // FootnoteReference is the 2nd child of the last paragraph
    if (n.lastChild!!.firstChild!!.nextSibling!!.pos() != 84) {
        t.error("unexpected position for footnote reference")
    }
}

@Test
fun blockPos(t: T) {
    val n = newExtensionParser().parse(POS_SOURCE.encodeToByteArray())
    val table = n.firstChild!!.nextSibling!!
    if (table.pos() != 12) {
        t.error("unexpected position for table")
    }
    val tableHeader = table.firstChild!!
    if (tableHeader.pos() != 12) {
        t.error("unexpected position for table header")
    }
    if (tableHeader.firstChild!!.pos() != 13) {
        t.error("unexpected position for 1st table header cell")
    }
    if (tableHeader.firstChild!!.nextSibling!!.pos() != 17) {
        t.error("unexpected position for 2nd table header cell")
    }
    val tableBody = table.lastChild!!
    if (tableBody.pos() != 32) {
        t.error("unexpected position for table body")
    }
    val tableRow = tableBody.firstChild!!
    if (tableRow.pos() != 32) {
        t.error("unexpected position for table row")
    }
    if (tableRow.firstChild!!.pos() != 33) {
        t.error("unexpected position for 1st table body cell")
    }
    if (tableRow.firstChild!!.nextSibling!!.pos() != 37) {
        t.error("unexpected position for 2nd table body cell")
    }
    val footnotedef = table.nextSibling!!
    if (footnotedef.pos() != 43) {
        t.error("unexpected position for footnote definition")
    }
    val defList = footnotedef.nextSibling!!
    if (defList.pos() != 60) {
        t.error("unexpected position for definition list")
    }
    if (defList.firstChild!!.pos() != 60) {
        t.error("unexpected position for definition term")
    }
    if (defList.lastChild!!.pos() != 65) {
        t.error("unexpected position for definition description")
    }
}

@Test
fun tablePosInterruptingParagraph(t: T) {
    val source = "Paragraph\n| a | b |\n| - | - |\n| 1 | 2 |\n".encodeToByteArray()
    val n = newExtensionParser().parse(source)
    val table = n.lastChild!!
    if (table.pos() != 10) {
        t.errorf("unexpected position for table: got %d, want 10", table.pos())
    }
    if (table.firstChild!!.pos() != 10) {
        t.errorf("unexpected position for table header: got %d, want 10", table.firstChild!!.pos())
    }
}
