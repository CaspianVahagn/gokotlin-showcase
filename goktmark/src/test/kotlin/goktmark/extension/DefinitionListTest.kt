// Port of definition_list_test.go.
package goktmark.extension

import go.testing.T
import gokotlin.testing.subtest
import goktmark.parser.newParser
import goktmark.parser.withExtensions
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withUnsafe
import goktmark.testutil.MarkdownToStringFunc
import goktmark.testutil.doTestCaseFile
import goktmark.testutil.newMarkdownToStringFunc
import kotlin.test.Test

@Test
fun definitionList(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newDefinitionListParser())),
        newRenderer(withUnsafe(), goktmark.renderer.html.withExtensions(newDefinitionListHTMLRenderer())),
    )
    doTestCaseFile(markdown, EXT_TESTDATA + "definition_list.txt", t)
}

@Test
fun definitionListWithGFMRendererOrder(t: T) {
    val orders = listOf(
        listOf(newGFMHTMLRenderer(), newDefinitionListHTMLRenderer()),
        listOf(newDefinitionListHTMLRenderer(), newGFMHTMLRenderer()),
    )
    for (exts in orders) {
        val markdown = newMarkdownToStringFunc(
            newParser(withExtensions(newDefinitionListParser(), newGFMParser())),
            newRenderer(goktmark.renderer.html.withExtensions(exts[0], exts[1])),
        )
        val got = markdown("Go\n:   A language.\n")
        val expected = "<dl>\n<dt>Go</dt>\n<dd>A language.</dd>\n</dl>\n"
        if (got != expected) {
            t.errorf("expected %q, got %q", expected, got)
        }
    }
}

private class TermAttributeCase(
    val name: String,
    val withParserAttribute: Boolean,
    val withExtensionAttribute: Boolean,
    val source: String,
    val expected: String,
)

private fun newTermAttributeMarkdown(c: TermAttributeCase): MarkdownToStringFunc {
    val ext = if (c.withExtensionAttribute) newDefinitionListParser(withAttribute()) else newDefinitionListParser()
    val p = if (c.withParserAttribute) {
        newParser(goktmark.parser.withAttribute(), withExtensions(ext))
    } else {
        newParser(withExtensions(ext))
    }
    return newMarkdownToStringFunc(p, newRenderer(goktmark.renderer.html.withExtensions(newDefinitionListHTMLRenderer())))
}

@Test
fun definitionListTermAttribute(t: T) {
    // A leading newline of source and expected is trimmed.
    val cases = listOf(
        TermAttributeCase(
            "disabled by default",
            false, false,
            """
Term {#term-foo .glossary}
: Desc
""",
            """
<dl>
<dt>Term {#term-foo .glossary}</dt>
<dd>Desc</dd>
</dl>
""",
        ),
        TermAttributeCase(
            "enabled by parser.WithAttribute",
            true, false,
            """
Term {#term-foo .glossary}
: Desc
""",
            """
<dl>
<dt id="term-foo" class="glossary">Term</dt>
<dd>Desc</dd>
</dl>
""",
        ),
        TermAttributeCase(
            "enabled by extension.WithAttribute",
            false, true,
            """
Term {#term-foo .glossary}
: Desc
""",
            """
<dl>
<dt id="term-foo" class="glossary">Term</dt>
<dd>Desc</dd>
</dl>
""",
        ),
        TermAttributeCase(
            "multiple terms for a description and following items",
            true, false,
            """
Term 1 {#t1}
Term 2 {.c2}
:   Definition a

Term 3 {#t3 .c3}
:   Definition b
""",
            """
<dl>
<dt id="t1">Term 1</dt>
<dt class="c2">Term 2</dt>
<dd>Definition a</dd>
<dt id="t3" class="c3">Term 3</dt>
<dd>Definition b</dd>
</dl>
""",
        ),
        TermAttributeCase(
            "each term is parsed separately",
            true, false,
            """
A {#a}
B
C {.c}
: Desc
""",
            """
<dl>
<dt id="a">A</dt>
<dt>B</dt>
<dt class="c">C</dt>
<dd>Desc</dd>
</dl>
""",
        ),
        TermAttributeCase(
            "invalid, escaped and non-trailing blocks stay literal",
            true, false,
            """
A {#a
B \{#b}
C {#c} d
: Desc
""",
            """
<dl>
<dt>A {#a</dt>
<dt>B {#b}</dt>
<dt>C {#c} d</dt>
<dd>Desc</dd>
</dl>
""",
        ),
    )
    for (c in cases) {
        t.subtest(c.name) { st ->
            val got = newTermAttributeMarkdown(c)(c.source.removePrefix("\n"))
            val expected = c.expected.removePrefix("\n")
            if (got != expected) {
                st.errorf("expected %q, got %q", expected, got)
            }
        }
    }
}
