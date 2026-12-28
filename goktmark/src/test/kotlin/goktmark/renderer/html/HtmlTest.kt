// Port of renderer/html/html_test.go. TestWithNodeRendererOverridesExtension is in extension/HtmlOverrideTest.kt (it needs the tasklist extension, and package html importing package extension is a Go import cycle).
package goktmark.renderer.html

import go.bytes.Buffer
import go.testing.T
import goktmark.ast.KindCodeSpan
import goktmark.ast.KindEmphasis
import goktmark.ast.KindStrong
import goktmark.ast.WalkContinue
import goktmark.ast.WalkSkipChildren
import goktmark.parser.newParser
import goktmark.renderer.Renderer
import kotlin.test.Test

private fun render(r: Renderer, source: String): String {
    val buf = Buffer()
    val src = source.toByteArray()
    r.render(buf, src, newParser().parse(src))
    return buf.string()
}

@Test
fun withNodeRendererOverridesCommonMark(t: T) {
    val strong = NodeRenderer { w, _, _, entering, _ ->
        if (entering) {
            w.writeString("<b class=\"important\">")
        } else {
            w.writeString("</b>")
        }
        WalkContinue
    }
    val r = newRenderer(withNodeRenderer(KindStrong, strong))
    val got = render(r, "This is **important**.\n")
    val want = "<p>This is <b class=\"important\">important</b>.</p>\n"
    if (got != want) {
        t.errorf("want %q, got %q", want, got)
    }
}

@Test
fun withNodeRenderersOverridesCommonMark(t: T) {
    val emphasis = NodeRenderer { w, _, _, entering, _ ->
        if (entering) {
            w.writeString("<i class=\"important\">")
        } else {
            w.writeString("</i>")
        }
        WalkContinue
    }
    val r = newRenderer(withNodeRenderers(mapOf(KindEmphasis to emphasis)))
    val got = render(r, "*important*\n")
    val want = "<p><i class=\"important\">important</i></p>\n"
    if (got != want) {
        t.errorf("want %q, got %q", want, got)
    }
}

@Test
fun withNodeRendererDecoratorTest(t: T) {
    val decorator: NodeRendererDecorator = { next ->
        NodeRenderer { w, source, n, entering, rc ->
            if (entering) {
                w.writeString("<!-- decorated -->")
            }
            next.render(w, source, n, entering, rc)
        }
    }
    val r = newRenderer(withNodeRendererDecorator(KindStrong, decorator))
    val got = render(r, "**important**\n")
    val want = "<p><!-- decorated --><strong>important</strong></p>\n"
    if (got != want) {
        t.errorf("want %q, got %q", want, got)
    }
}

/**
 * A reader without the WriterTo fast path of strings.Reader, so io.Copy goes through Write (upstream: `readerOnly{strings.NewReader(value)}`).
 * The io.EOF that the Go reader throws goes back to Go as io.EOF.
 */
private class ReaderOnly(private val r: go.io.Reader) : go.io.Reader {
    override fun read(p: ByteArray): Int = r.read(p)
}

@Test
fun contextWritersSatisfyIOWriterContract(t: T) {
    val value = "a < b && c > d \"q\" \u0000 あ"
    var copied = 0
    var failure = ""
    val codeSpan = NodeRenderer { _, _, _, entering, rc ->
        if (!entering) {
            WalkContinue
        } else {
            val writers = listOf(contextTextWriter(rc), contextHTMLWriter(rc), contextLinkURLWriter(rc))
            for (cw in writers) {
                val readers = listOf<go.io.Reader>(go.strings.newReader(value), ReaderOnly(go.strings.newReader(value)))
                for (r in readers) {
                    val n = go.io.copy(cw, r)
                    if (n != value.toByteArray().size.toLong()) {
                        failure = "wrote $n bytes, want ${value.toByteArray().size}"
                    }
                    copied++
                }
            }
            WalkSkipChildren
        }
    }
    val source = "`x`\n".toByteArray()
    val r = newRenderer(withNodeRenderer(KindCodeSpan, codeSpan))
    r.render(go.io.discard, source, newParser().parse(source))
    if (failure != "") {
        t.fatal(failure)
    }
    if (copied != 6) {
        t.fatalf("io.Copy called %d times, want 6", copied)
    }
}
