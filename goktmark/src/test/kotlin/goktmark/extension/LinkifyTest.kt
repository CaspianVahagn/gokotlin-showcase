// Port of linkify_test.go.
package goktmark.extension

import go.bytes.Buffer
import go.regexp.mustCompile
import go.testing.T
import goktmark.parser.newParser
import goktmark.parser.withExtensions
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withUnsafe
import goktmark.renderer.html.withXHTML
import goktmark.testutil.MarkdownTestCase
import goktmark.testutil.MarkdownTestCaseOptions
import goktmark.testutil.doTestCase
import goktmark.testutil.doTestCaseFile
import goktmark.testutil.newMarkdownToStringFunc
import kotlin.test.Test

private fun case(no: Int, markdown: String, expected: String) = MarkdownTestCase(no, "", MarkdownTestCaseOptions(), markdown, expected)

@Test
fun linkify(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newLinkifyParser())),
        newRenderer(withUnsafe()),
    )
    doTestCaseFile(markdown, EXT_TESTDATA + "linkify.txt", t)
}

@Test
fun linkifyWithAllowedProtocols(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(
            withExtensions(
                newLinkifyParser(
                    withAllowedProtocols(listOf("ssh:")),
                    withURLRegexp(mustCompile("""\w+://[^\s]+""")),
                ),
            ),
        ),
        newRenderer(withXHTML(), withUnsafe()),
    )
    doTestCase(
        markdown,
        case(
            1,
            "hoge ssh://user@hoge.com. http://example.com/",
            "<p>hoge <a href=\"ssh://user@hoge.com\">ssh://user@hoge.com</a>. http://example.com/</p>",
        ),
        t,
    )
}

@Test
fun linkifyWithWWWRegexp(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newLinkifyParser(withWWWRegexp(mustCompile("""www\.example\.com"""))))),
        newRenderer(withXHTML(), withUnsafe()),
    )
    doTestCase(
        markdown,
        case(1, "www.google.com www.example.com", "<p>www.google.com <a href=\"http://www.example.com\">www.example.com</a></p>"),
        t,
    )
}

@Test
fun linkifyWithEmailRegexp(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newLinkifyParser(withEmailRegexp(mustCompile("""user@example\.com"""))))),
        newRenderer(withXHTML(), withUnsafe()),
    )
    doTestCase(
        markdown,
        case(1, "hoge@example.com user@example.com", "<p>hoge@example.com <a href=\"mailto:user@example.com\">user@example.com</a></p>"),
        t,
    )
}

@Test
fun linkifyWithEmphasisFastpath(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newLinkifyParser())),
        newRenderer(withUnsafe()),
    )
    doTestCase(
        markdown,
        case(
            1,
            "a **http://www.example.com** b",
            "<p>a <strong><a href=\"http://www.example.com\">http://www.example.com</a></strong> b</p>",
        ),
        t,
    )
    doTestCase(
        markdown,
        case(2, "a **www.example.com** b", "<p>a <strong><a href=\"http://www.example.com\">www.example.com</a></strong> b</p>"),
        t,
    )
    doTestCase(
        markdown,
        case(3, "a **user@example.com** b", "<p>a <strong><a href=\"mailto:user@example.com\">user@example.com</a></strong> b</p>"),
        t,
    )

    val markdown2 = newMarkdownToStringFunc(
        newParser(
            withExtensions(
                newLinkifyParser(
                    withEmailRegexp(mustCompile("""user@example\.com""")),
                    withWWWRegexp(mustCompile("""www\.example\.com""")),
                    withURLRegexp(mustCompile("""\w+://[^\s]+""")),
                ),
            ),
        ),
        newRenderer(withUnsafe()),
    )
    doTestCase(
        markdown2,
        case(
            4,
            "a **http://www.example.com** b",
            "<p>a <strong><a href=\"http://www.example.com\">http://www.example.com</a></strong> b</p>",
        ),
        t,
    )
    doTestCase(
        markdown2,
        case(5, "a **www.example.com** b", "<p>a <strong><a href=\"http://www.example.com\">www.example.com</a></strong> b</p>"),
        t,
    )
    doTestCase(
        markdown,
        case(6, "a **user@example.com** b", "<p>a <strong><a href=\"mailto:user@example.com\">user@example.com</a></strong> b</p>"),
        t,
    )
}

/** The texts of [n]'s children: `[start,stop)` and a `+` for a soft line break, `<Kind>` for other nodes. */
private fun textRanges(n: goktmark.ast.Node): String {
    val b = StringBuilder()
    var c = n.firstChild
    while (c != null) {
        if (c is goktmark.ast.Text) {
            b.append("[").append(c.value.start).append(",").append(c.value.stop).append(")")
            if (c.softLineBreak()) b.append("+")
        } else {
            b.append("<").append(c.kind.toString()).append(">")
        }
        b.append(" ")
        c = c.nextSibling
    }
    return b.toString().trimEnd()
}

// goktmark's own: the inline parsing skips linkify where it rejects and extends the Text it has just made in place.
// The Text nodes must stay those of upstream (checked against reference/goldmark): merged across rejected spaces, split at a
// soft line break, at other nodes and where linkify consumed the space before a link.
@Test
fun linkifyTextMerging(t: T) {
    val p = newParser(withExtensions(newLinkifyParser()))
    val cases = listOf(
        "a b `c` d e\nf g" to "[0,4) <CodeSpan> [7,11)+ [12,15)",
        "see www.example.com and more\nnext" to "[0,3) [3,4) <AutoLink> [19,28)+ [29,33)",
        "x *y* z http://a.b/ w" to "[0,2) <Emphasis> [5,7) [7,8) <AutoLink> [19,21)",
    )
    for ((src, want) in cases) {
        val doc = p.parse(src.encodeToByteArray())
        val got = textRanges(doc.firstChild!!)
        if (got != want) t.errorf("%q: got %s, want %s", src, got, want)
    }
}

// A "www." link before bytes that are not UTF-8 keeps them in the href, as goldmark does.
@Test
fun linkifyKeepsBytesThatAreNotUTF8(t: T) {
    val parser = newParser(withExtensions(newLinkifyParser()))
    val renderer = newRenderer(withUnsafe())
    val source = "www.a".encodeToByteArray() + byteArrayOf(-1)

    val out = Buffer()
    renderer.render(out, source, parser.parse(source))

    val bad = source.toGoString(4)
    val expected = "<p><a href=\"http://www.$bad\">www.$bad</a></p>\n"
    if (out.string() != expected) t.errorf("got %q, want %q", out.string(), expected)
}
