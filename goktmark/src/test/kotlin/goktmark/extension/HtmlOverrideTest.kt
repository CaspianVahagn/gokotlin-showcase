// TestWithNodeRendererOverridesExtension of renderer/html/html_test.go: it needs the tasklist extension, and a test of package html
// that imports package extension would be an import cycle in Go (upstream's test is in package html_test).
package goktmark.extension

import go.bytes.Buffer
import go.testing.T
import goktmark.ast.KindParagraph
import goktmark.ast.WalkContinue
import goktmark.parser.newParser
import goktmark.renderer.html.NodeRenderer
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withNodeRenderer
import kotlin.test.Test

@Test
fun withNodeRendererOverridesExtension(t: T) {
    val paragraph = NodeRenderer { w, _, _, entering, _ ->
        if (entering) {
            w.writeString("<div>")
        } else {
            w.writeString("</div>")
        }
        WalkContinue
    }
    val r = newRenderer(
        goktmark.renderer.html.withExtensions(newTaskListItemHTMLRenderer()),
        withNodeRenderer(KindParagraph, paragraph),
    )
    val buf = Buffer()
    val src = "- [ ] todo\n".encodeToByteArray()
    r.render(buf, src, newParser().parse(src))
    val got = buf.string()
    val want = "<ul>\n<li><div>[ ] todo</div></li>\n</ul>\n"
    if (got != want) {
        t.errorf("want %q, got %q", want, got)
    }
}
