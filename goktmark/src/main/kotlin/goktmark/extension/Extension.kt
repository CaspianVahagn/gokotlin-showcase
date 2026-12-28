// Package extension provides the extensions of goldmark: GFM (tables, strikethrough, linkify, task lists), footnotes, definition
// lists and the typographer.
package goktmark.extension

import goktmark.ast.BlockNode
import goktmark.parser.parseAttributes
import goktmark.renderer.html.IsInTightBlockFunc
import goktmark.text.EOF
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.text.newReader
import goktmark.util.b
import goktmark.util.isBlank
import goktmark.util.isPunct

/** The options that WithXHTML returns (one object for the table, task list and footnote renderers). */
class WithXHTMLOption internal constructor(private val value: Boolean) :
    TableHTMLRendererOption,
    TaskListItemHTMLRendererOption,
    FootnoteHTMLRendererOption {
    override fun applyTableHTMLRendererOption(c: TableHTMLRendererConfig) {
        c.xhtml = value
    }

    override fun applyTaskListItemHTMLRendererOption(c: TaskListItemHTMLRendererConfig) {
        c.xhtml = value
    }

    override fun applyFootnoteHTMLRendererOption(c: FootnoteHTMLRendererConfig) {
        c.xhtml = true
    }
}

/** WithXHTML is a functional option that indicates that table, task list, and footnote elements should be rendered as XHTML. */
fun withXHTML(): WithXHTMLOption = WithXHTMLOption(true)

/**
 * WithAttribute is a functional option that enables custom attributes. For definition lists, a trailing attribute block of a term
 * is parsed as attributes of the term even if parser.WithAttribute is not enabled.
 */
fun withAttribute() = DefinitionListParserOption { c -> c.attribute = true }

/** WithIsInTightBlockFunc is a functional option that sets the function to determine whether the list item is in a tight block. */
fun withIsInTightBlockFunc(f: IsInTightBlockFunc) = TaskListItemHTMLRendererOption { c -> c.isInTightBlockFunc = f }

internal fun parseLastLineAttributes(node: BlockNode, reader: Reader) {
    val lastIndex = node.sourceLen() - 1
    if (lastIndex < 0) return
    var lastLine = node.sourceAt(lastIndex)
    val lr = newReader(reader.source(), reader.decoder())
    lr.setPosition(0, lastLine)

    while (true) {
        val c = lr.peek()
        if (c == EOF || c == '\n'.b) break
        if (c == '\\'.b) {
            lr.advance(1)
            if (isPunct(lr.peek())) {
                lr.advance(1)
            }
            continue
        }
        if (c == '{'.b) {
            val (sl, start) = lr.position()
            val attrs = parseAttributes(lr)
            if (attrs != null) {
                val (nl, _) = lr.peekLine()
                if (nl == null || isBlank(nl)) {
                    for (attr in attrs) {
                        node.setAttribute(attr.name, attr.value)
                    }
                    lastLine = Segment(lastLine.start, start.start, lastLine.padding, lastLine.forceNewline)
                    lastLine = lastLine.trimRightSpace(reader.source())
                    node.setSourceAt(lastIndex, lastLine)
                    return
                }
            }
            lr.setPosition(sl, start)
        }
        lr.advance(1)
    }
}
