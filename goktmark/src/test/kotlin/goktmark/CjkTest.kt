// Port of cjk_test.go.
package goktmark

import go.testing.T
import gokotlin.testing.subtest
import goktmark.extension.newLinkifyParser
import goktmark.parser.newParser
import goktmark.parser.withExtensions
import goktmark.parser.withEscapedSpace
import goktmark.renderer.html.CSSText3LineBreakStrategy
import goktmark.renderer.html.LineBreakStrategy
import goktmark.renderer.html.SimpleEastAsianLineBreakStrategy
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withHardWraps
import goktmark.renderer.html.withLineBreakStrategy
import goktmark.renderer.html.withUnsafe
import goktmark.renderer.html.withXHTML
import goktmark.testutil.MarkdownTestCase
import goktmark.testutil.MarkdownTestCaseOptions
import goktmark.testutil.MarkdownToStringFunc
import goktmark.testutil.doTestCase
import goktmark.testutil.newMarkdownToStringFunc
import kotlin.test.Test

private class LineBreakCase(val name: String, val source: String, val css: String, val simple: String)

@Test
fun lineBreaksAroundInlineNodes(t: T) {
    val tests = listOf(
        LineBreakCase(
            "link code", "commit\n[`abc`](https://example.com)の",
            "<p>commit\n<a href=\"https://example.com\"><code>abc</code></a>の</p>\n", "",
        ),
        LineBreakCase(
            "autolink", "See\n<https://example.com>の",
            "<p>See\n<a href=\"https://example.com\">https://example.com</a>の</p>\n", "",
        ),
        LineBreakCase(
            "image", "See\n![図](a.png)\nagain",
            "<p>See<img src=\"a.png\" alt=\"図\">again</p>\n",
            "<p>See\n<img src=\"a.png\" alt=\"図\">\nagain</p>\n",
        ),
        LineBreakCase(
            "japanese before image", "日本\n![語](a.png)",
            "<p>日本<img src=\"a.png\" alt=\"語\"></p>\n",
            "<p>日本<img src=\"a.png\" alt=\"語\"></p>\n",
        ),
        LineBreakCase(
            "empty image", "See\n![](a.png)の",
            "<p>See<img src=\"a.png\" alt=\"\">の</p>\n",
            "<p>See\n<img src=\"a.png\" alt=\"\">の</p>\n",
        ),
        LineBreakCase("image next to japanese", "あ\n![](a.png)\nい", "<p>あ<img src=\"a.png\" alt=\"\">い</p>\n", ""),
        LineBreakCase(
            "link boundary", "[*a*\n](https://example.com)の",
            "<p><a href=\"https://example.com\"><em>a</em></a>の</p>\n",
            "<p><a href=\"https://example.com\"><em>a</em>\n</a>の</p>\n",
        ),
        LineBreakCase(
            "nested content", "[*あ*\n](https://example.com)の",
            "<p><a href=\"https://example.com\"><em>あ</em></a>の</p>\n", "",
        ),
        LineBreakCase(
            "code last", "[`abc`](https://example.com)\n日本",
            "<p><a href=\"https://example.com\"><code>abc</code></a>日本</p>\n",
            "<p><a href=\"https://example.com\"><code>abc</code></a>\n日本</p>\n",
        ),
        LineBreakCase(
            "image alt", "![a\n](a.png)日本",
            "<p><img src=\"a.png\" alt=\"a\">日本</p>\n",
            "<p><img src=\"a.png\" alt=\"a\n\">日本</p>\n",
        ),
    )
    val strategies = listOf<Pair<String, LineBreakStrategy>>("css" to CSSText3LineBreakStrategy, "simple" to SimpleEastAsianLineBreakStrategy)
    for ((name, strategy) in strategies) {
        val markdown = newMarkdownToStringFunc(newParser(), newRenderer(withLineBreakStrategy(strategy)))
        for (tc in tests) {
            t.subtest(name + "/" + tc.name) { st ->
                var want = tc.css
                if (name == "simple" && tc.simple != "") {
                    want = tc.simple
                }
                val got = markdown(tc.source)
                if (got != want) {
                    st.errorf("got %q, want %q", got, want)
                }
            }
        }
    }
}

private fun case(m: MarkdownToStringFunc, no: Int, description: String, markdown: String, expected: String, t: T) {
    doTestCase(m, MarkdownTestCase(no, description, MarkdownTestCaseOptions(), markdown, expected), t)
}

@Test
fun escapedSpace(t: T) {
    var markdown = newMarkdownToStringFunc(newParser(), newRenderer(withXHTML(), withUnsafe()))
    case(
        markdown, 1,
        "Without spaces around an emphasis started with east asian punctuations, it is not interpreted as an emphasis(as defined in CommonMark spec)",
        "太郎は**「こんにちわ」**と言った\nんです", "<p>太郎は**「こんにちわ」**と言った\nんです</p>", t,
    )
    case(
        markdown, 2,
        "With spaces around an emphasis started with east asian punctuations, it is interpreted as an emphasis(but remains unnecessary spaces)",
        "太郎は **「こんにちわ」** と言った\nんです", "<p>太郎は <strong>「こんにちわ」</strong> と言った\nんです</p>", t,
    )

    // EscapedSpace
    markdown = newMarkdownToStringFunc(
        newParser(withEscapedSpace()),
        newRenderer(withXHTML(), withUnsafe(), withLineBreakStrategy(SimpleEastAsianLineBreakStrategy)),
    )
    case(
        markdown, 3, "With spaces around an emphasis started with east asian punctuations,it is interpreted as an emphasis",
        "太郎は\\ **「こんにちわ」**\\ と言った\nんです", "<p>太郎は<strong>「こんにちわ」</strong>と言ったんです</p>", t,
    )

    // ' ' triggers Linkify extension inline parser.
    // Escaped spaces should not trigger the inline parser.
    markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newLinkifyParser()), withEscapedSpace()),
        newRenderer(withXHTML(), withUnsafe(), withLineBreakStrategy(SimpleEastAsianLineBreakStrategy)),
    )
    case(
        markdown, 4, "Escaped space and linkfy extension",
        "太郎は\\ **「こんにちわ」**\\ と言った\nんです", "<p>太郎は<strong>「こんにちわ」</strong>と言ったんです</p>", t,
    )
}

@Test
fun eastAsianLineBreaks(t: T) {
    var markdown = newMarkdownToStringFunc(newParser(), newRenderer(withXHTML(), withUnsafe()))
    case(
        markdown, 1, "Soft line breaks are rendered as a newline, so some asian users will see it as an unnecessary space",
        "太郎は\\ **「こんにちわ」**\\ と言った\nんです", "<p>太郎は\\ <strong>「こんにちわ」</strong>\\ と言った\nんです</p>", t,
    )

    // Enables EastAsianLineBreaks
    markdown = newMarkdownToStringFunc(
        newParser(withEscapedSpace()),
        newRenderer(withXHTML(), withUnsafe(), withLineBreakStrategy(SimpleEastAsianLineBreakStrategy)),
    )
    case(
        markdown, 2, "Soft line breaks between east asian wide characters are ignored",
        "太郎は\\ **「こんにちわ」**\\ と言った\nんです", "<p>太郎は<strong>「こんにちわ」</strong>と言ったんです</p>", t,
    )
    case(
        markdown, 3, "Soft line breaks between east asian wide characters(w/ strong) are ignored",
        "太郎は\\ **「こんにちわ」**\\ と言った\n**ん**です", "<p>太郎は<strong>「こんにちわ」</strong>と言った<strong>ん</strong>です</p>", t,
    )
    case(
        markdown, 4, "Soft line breaks between east asian wide characters(w/ link) are ignored",
        "太郎は\\ **「こんにちわ」**\\ と言った\n[ん](./test)です", "<p>太郎は<strong>「こんにちわ」</strong>と言った<a href=\"./test\">ん</a>です</p>", t,
    )
    case(
        markdown, 5, "Soft line breaks between east asian wide characters(w/ leading spaces) are ignored",
        "太郎は\\ **「こんにちわ」**\\ と言った\n んです", "<p>太郎は<strong>「こんにちわ」</strong>と言ったんです</p>", t,
    )
    case(
        markdown, 6, "Soft line breaks between east asian wide characters(w/ codespan) are ignored",
        "太郎は\\ **「こんにちわ」**\\ と言った\n`ん`です", "<p>太郎は<strong>「こんにちわ」</strong>と言った<code>ん</code>です</p>", t,
    )
    case(
        markdown, 7, "Soft line breaks between east asian wide characters(w/ codespans) are ignored",
        "太郎は\\ **「こんにちわ」**\\ と言a`た`\n`ん`です", "<p>太郎は<strong>「こんにちわ」</strong>と言a<code>た</code><code>ん</code>です</p>", t,
    )
    case(
        markdown, 8, "Soft line breaks between ascii characters(w/ codespan) are not ignored",
        "Access is enforced in\n`internal/app/server.go`.", "<p>Access is enforced in\n<code>internal/app/server.go</code>.</p>", t,
    )
    case(
        markdown, 9, "Soft line breaks between east asian wide characters(w/ numeric references) are ignored",
        "&#x65e5;\n&#x672c;", "<p>日本</p>", t,
    )
    case(
        markdown, 10, "Soft line breaks between western characters are rendered as a newline",
        "太郎は\\ **「こんにちわ」**\\ と言ったa\nbんです", "<p>太郎は<strong>「こんにちわ」</strong>と言ったa\nbんです</p>", t,
    )
    case(
        markdown, 11, "Soft line breaks between a western character and an east asian wide character are rendered as a newline",
        "太郎は\\ **「こんにちわ」**\\ と言ったa\nんです", "<p>太郎は<strong>「こんにちわ」</strong>と言ったa\nんです</p>", t,
    )
    case(
        markdown, 12, "Soft line breaks between an east asian wide character and a western character are rendered as a newline",
        "太郎は\\ **「こんにちわ」**\\ と言った\nbんです", "<p>太郎は<strong>「こんにちわ」</strong>と言った\nbんです</p>", t,
    )

    // WithHardWraps take precedence over WithEastAsianLineBreaks
    markdown = newMarkdownToStringFunc(
        newParser(withEscapedSpace()),
        newRenderer(withXHTML(), withUnsafe(), withHardWraps(), withLineBreakStrategy(SimpleEastAsianLineBreakStrategy)),
    )
    case(
        markdown, 13, "WithHardWraps take precedence over WithEastAsianLineBreaks",
        "太郎は\\ **「こんにちわ」**\\ と言った\nんです", "<p>太郎は<strong>「こんにちわ」</strong>と言った<br />\nんです</p>", t,
    )

    markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newLinkifyParser())),
        newRenderer(withXHTML(), withUnsafe(), withLineBreakStrategy(SimpleEastAsianLineBreakStrategy)),
    )
    case(
        markdown, 14, "WithEastAsianLineBreaks and linkfy extension",
        "太郎は\\ **「こんにちわ」**\\ と言った\r\nんです", "<p>太郎は\\ <strong>「こんにちわ」</strong>\\ と言ったんです</p>", t,
    )
    case(
        markdown, 15, "Soft line breaks between east asian wide characters or punctuations are ignored",
        "太郎は\\ **「こんにちわ」**\\ と、\r\n言った\r\nんです", "<p>太郎は\\ <strong>「こんにちわ」</strong>\\ と、言ったんです</p>", t,
    )
    case(
        markdown, 16, "Soft line breaks between an east asian wide character and a western character are ignored",
        "私はプログラマーです。\n東京の会社に勤めています。\nGoでWebアプリケーションを開発しています。",
        "<p>私はプログラマーです。東京の会社に勤めています。\nGoでWebアプリケーションを開発しています。</p>", t,
    )

    // Tests with EastAsianLineBreaksCSS3Draft
    markdown = newMarkdownToStringFunc(
        newParser(),
        newRenderer(withXHTML(), withUnsafe(), withLineBreakStrategy(CSSText3LineBreakStrategy)),
    )
    case(
        markdown, 17, "Soft line breaks between a western character and an east asian wide character are ignored",
        "太郎は\\ **「こんにちわ」**\\ と言ったa\nんです", "<p>太郎は\\ <strong>「こんにちわ」</strong>\\ と言ったaんです</p>", t,
    )
    case(
        markdown, 18, "Soft line breaks between an east asian wide character and a western character are ignored",
        "太郎は\\ **「こんにちわ」**\\ と言った\nbんです", "<p>太郎は\\ <strong>「こんにちわ」</strong>\\ と言ったbんです</p>", t,
    )
    case(
        markdown, 19, "Soft line breaks between an east asian wide character and a western character are ignored",
        "私はプログラマーです。\n東京の会社に勤めています。\nGoでWebアプリケーションを開発しています。",
        "<p>私はプログラマーです。東京の会社に勤めています。GoでWebアプリケーションを開発しています。</p>", t,
    )
    case(
        markdown, 20, "Soft line breaks around western punctuation are converted to spaces",
        "This is one sentence.\nThis is another one,\nwith a comma.", "<p>This is one sentence.\nThis is another one,\nwith a comma.</p>", t,
    )
}
