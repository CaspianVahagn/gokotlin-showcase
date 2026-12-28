// Port of ast_test.go (package goldmark_test).
package goktmark

import go.testing.T
import gokotlin.testing.subtest
import goktmark.ast.AutoLink
import goktmark.ast.BlockNode
import goktmark.ast.CodeSpan
import goktmark.ast.Link
import goktmark.ast.Node
import goktmark.ast.RawHTML
import goktmark.ast.Text
import goktmark.ast.withSource
import goktmark.parser.newContext
import goktmark.parser.newParser
import goktmark.parser.withContext
import goktmark.parser.withPrettyPrint
import kotlin.test.Test

private class BlankLinesCase(val name: String, val source: String, val node: (Node) -> Node, val expected: Boolean)

@Test
fun hasBlankPreviousLines(t: T) {
    val cases = listOf(
        BlankLinesCase("nesting paragraphs in blockquotes", "\n> a\n> \n> b\n", { n -> n.firstChild!!.firstChild!!.nextSibling!! }, true),
        BlankLinesCase(
            "nesting HTML blocks in blockquotes",
            "\n> <!-- a -->\n> \n> <!-- b -->\n",
            { n -> n.firstChild!!.firstChild!!.nextSibling!! },
            true,
        ),
        BlankLinesCase("nesting HTML blocks in blockquotes", "\n> <!-- a -->\n> <!-- b -->\n", { n -> n.firstChild!!.firstChild!!.nextSibling!! }, false),
        BlankLinesCase("nesting loose lists in blockquotes", "\n> - a\n> \n> - b\n", { n -> n.firstChild!!.firstChild!!.firstChild!!.nextSibling!! }, true),
        BlankLinesCase("nesting tight lists in blockquotes", "\n> - a\n> - b\n", { n -> n.firstChild!!.firstChild!!.firstChild!!.nextSibling!! }, false),
        BlankLinesCase("nesting paragraphs in lists", "\n- a\n\n  b\n", { n -> n.firstChild!!.firstChild!!.firstChild!!.nextSibling!! }, true),
    )
    for (cs in cases) {
        t.subtest(cs.name) { st ->
            val n = newParser().parse(cs.source.toByteArray())
            if ((cs.node(n) as BlockNode).hasBlankPreviousLines() != cs.expected) {
                st.errorf("expected %v, got %v", cs.expected, !cs.expected)
            }
        }
    }
}

@Test
fun inlinePos(t: T) {
    val source = (
        "[bar][]\n\n[foo][bar]\n\n[bar]\n\n[foo](http://example.com)\n\naaaa **b** \n\n![aaa](http://example.com/foo.png \"title\")\n\n" +
            "[bar]: \n  /url \"ti\n  tle\"\n"
        ).toByteArray()
    val n = newParser().parse(source)
    val p1 = n.firstChild!!
    val p2 = p1.nextSibling!!
    val p3 = p2.nextSibling!!
    val p4 = p3.nextSibling!!
    val p5 = p4.nextSibling!!
    val p6 = p5.nextSibling!!
    if (p1.firstChild!!.pos() != 0) {
        t.error("unexpected position for 1st link reference")
    }
    if (p2.firstChild!!.pos() != 9) {
        t.error("unexpected position for 2nd link reference")
    }
    if (p3.firstChild!!.pos() != 21) {
        t.error("unexpected position for 3rd link reference")
    }
    if (p4.firstChild!!.pos() != 28) {
        t.error("unexpected position for 1st inline link ")
    }
    if (p5.firstChild!!.nextSibling!!.pos() != 60) {
        t.error("unexpected position for 1st emphasis")
    }
    if (p6.firstChild!!.pos() != 68) {
        t.error("unexpected position for 1st image")
    }
}

@Test
fun blockPos(t: T) {
    val source = (
        "paragraph text\n\n## heading\n\n---\n\n> blockquote\n\n- list item\n\n1. ordered\n\n    indented code\n\n" +
            "```go\nfenced code\n```" + "\n\n<!-- html block -->\n\n[bar]: /url"
        ).toByteArray()
    val n = newParser().parse(source)
    val paragraph = n.firstChild!!
    val heading = paragraph.nextSibling!!
    val thematicBreak = heading.nextSibling!!
    val blockquote = thematicBreak.nextSibling!!
    val unorderedList = blockquote.nextSibling!!
    val orderedList = unorderedList.nextSibling!!
    val codeBlock = orderedList.nextSibling!!
    val htmlBlock = codeBlock.nextSibling!!
    val linkRefDef = htmlBlock.nextSibling!!
    if (paragraph.pos() != 0) {
        t.error("unexpected position for paragraph")
    }
    if (heading.pos() != 16) {
        t.error("unexpected position for heading")
    }
    if (thematicBreak.pos() != 28) {
        t.error("unexpected position for thematic break")
    }
    if (blockquote.pos() != 33) {
        t.error("unexpected position for blockquote")
    }
    if (unorderedList.pos() != 47) {
        t.error("unexpected position for unordered list")
    }
    if (orderedList.pos() != 60) {
        t.error("unexpected position for ordered list")
    }
    if (codeBlock.pos() != 91) {
        t.error("unexpected position for fenced code block")
    }
    if (htmlBlock.pos() != 114) {
        t.error("unexpected position for html block")
    }
    if (linkRefDef.pos() != 135) {
        t.error("unexpected position for link reference definition")
    }
}

@Test
fun blockPosWithTabs(t: T) {
    val source = ">\t# x\n".toByteArray()
    val n = newParser().parse(source)
    val blockquote = n.firstChild!!
    if (blockquote.pos() != 0) {
        t.error("unexpected position for blockquote")
    }
    val heading = blockquote.firstChild!!
    if (heading.pos() != 2) {
        t.error("unexpected position for heading")
    }
}

@Test
fun rawText(t: T) {
    val source = (
        "`inline &amp; value` inline &amp; value <code class=\"&AElig;\">inline &AElig; value</code>" +
            "<http://www.example.com/&AElig;>[aaa](http://www.example.com/&AElig;)"
        ).toByteArray()
    val ctx = newContext()
    val n = newParser().parse(source, withContext(ctx))
    val code1 = n.firstChild!!.firstChild as CodeSpan
    // inline code value is a raw text
    if (code1.value.value(source) != "inline &amp; value") {
        t.error("unexpected value for 1st code span")
    }
    // inline text is a normal text
    val text = code1.nextSibling as Text
    if (text.value.value(source) != " inline & value ") {
        t.error("unexpected value for text")
    }
    // opening raw html is a raw text
    val code2 = text.nextSibling as RawHTML
    if (code2.value.value(source) != "<code class=\"&AElig;\">") {
        t.error("unexpected value for raw html")
    }
    // text inside raw html is a text
    val text2 = code2.nextSibling as Text
    if (text2.value.value(source) != "inline Æ value") {
        t.error("unexpected value for text")
    }
    // closing raw html is a raw text
    val code3 = text2.nextSibling as RawHTML
    if (code3.value.value(source) != "</code>") {
        t.error("unexpected value for raw html")
    }
    // autolink text, label, destination are raw texts
    val autolink = code3.nextSibling as AutoLink
    if (autolink.destination.value(source) != "http://www.example.com/&AElig;") {
        t.error("unexpected value for autolink")
    }
    if (autolink.label.value(source) != "http://www.example.com/&AElig;") {
        t.error("unexpected value for autolink")
    }
    if (autolink.text.value(source) != "<http://www.example.com/&AElig;>") {
        t.error("unexpected value for autolink")
    }
    // link destination is a text
    val link = autolink.nextSibling as Link
    if (link.destination.value(source) != "http://www.example.com/Æ") {
        t.error("unexpected value for link destination")
    }
}

@Test
fun pp(t: T) {
    val source = (
        "`inline &amp; value` inline &amp; value <code class=\"&AElig;\">inline &AElig; value</code>" +
            "<http://www.example.com/&AElig;>[aaa](http://www.example.com/&AElig; \"\\.&AElig;\")"
        ).toByteArray()
    newParser().parse(source, withPrettyPrint(withSource(false)))
}
