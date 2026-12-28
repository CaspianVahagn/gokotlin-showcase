// Port of strikethrough_test.go, typographer_test.go and tasklist_test.go.
package goktmark.extension

import go.testing.T
import goktmark.parser.newParser
import goktmark.parser.withExtensions
import goktmark.renderer.html.newRenderer
import goktmark.renderer.html.withUnsafe
import goktmark.testutil.doTestCaseFile
import goktmark.testutil.newMarkdownToStringFunc
import kotlin.test.Test

@Test
fun strikethrough(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newStrikethroughParser())),
        newRenderer(withUnsafe(), goktmark.renderer.html.withExtensions(newStrikethroughHTMLRenderer())),
    )
    doTestCaseFile(markdown, EXT_TESTDATA + "strikethrough.txt", t)
}

@Test
fun typographer(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newTypographerParser())),
        newRenderer(withUnsafe()),
    )
    doTestCaseFile(markdown, EXT_TESTDATA + "typographer.txt", t)
}

@Test
fun taskList(t: T) {
    val markdown = newMarkdownToStringFunc(
        newParser(withExtensions(newTaskListItemParser())),
        newRenderer(withUnsafe(), goktmark.renderer.html.withExtensions(newTaskListItemHTMLRenderer())),
    )
    doTestCaseFile(markdown, EXT_TESTDATA + "tasklist.txt", t)
}
