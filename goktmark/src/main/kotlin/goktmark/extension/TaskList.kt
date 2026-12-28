package goktmark.extension

import goktmark.ast.ListItem
import goktmark.ast.Node
import goktmark.ast.WalkContinue
import goktmark.ast.WalkStatus
import goktmark.ast.KindParagraph
import goktmark.parser.Config
import goktmark.parser.Context
import goktmark.parser.Extension
import goktmark.parser.InlineParser
import goktmark.parser.Nil
import goktmark.parser.Option
import goktmark.parser.withInlineParsers
import goktmark.renderer.html.IsInTightBlockFunc
import goktmark.renderer.html.NodeRenderer
import goktmark.renderer.html.openTag
import goktmark.renderer.html.ParagraphAttributeFilter
import goktmark.renderer.html.withNodeRenderers
import goktmark.text.IdentityDecoder
import goktmark.text.Reader
import goktmark.text.newMultiLineValueFromString
import goktmark.util.BufWriter
import goktmark.util.PrioritizedValue
import goktmark.util.b
import goktmark.util.isSpace
import goktmark.renderer.html.Config as HTMLConfig

/** TaskStatus represents the status of a task in a task list. */
value class TaskStatus(val value: String)

/** TaskStatusActive indicates that the task is active (not completed). */
val TaskStatusActive = TaskStatus("active")

/** TaskStatusCompleted indicates that the task is completed. */
val TaskStatusCompleted = TaskStatus("completed")

private const val TASK_STATUS_ATTRIBUTE_NAME = "task-status"

/** IsTask returns true if the given node is a task list item. */
fun isTask(node: Node): Boolean {
    val listItem = node as? ListItem ?: return false
    return listItem.attribute(TASK_STATUS_ATTRIBUTE_NAME) != null
}

/** TaskStatusOf returns the TaskStatus of the given node if it is a task list item, or null (upstream's `ok == false`). */
fun taskStatusOf(node: Node): TaskStatus? {
    val listItem = node as? ListItem ?: return null
    val attr = listItem.attribute(TASK_STATUS_ATTRIBUTE_NAME) ?: return null
    return TaskStatus(attr.str(EMPTY_SOURCE)) // value is always an owned string, so this is safe
}

private val EMPTY_SOURCE = ByteArray(0)

/** The end of the checkbox `[ ]`, `[x]` or `[X]` at the start of the line including the spaces after it, or -1. */
private fun scanTaskCheckbox(line: ByteArray): Int {
    if (line.size < 3 || line[0] != '['.b) return -1
    val value = line[1]
    if (!isSpace(value) && value != 'x'.b && value != 'X'.b) return -1
    if (line[2] != ']'.b) return -1
    var end = 3
    while (end < line.size && isSpace(line[end])) {
        end++
    }
    return end
}

/** A parser of the checkboxes in list items. This parser must take precedence over the parser.LinkParser. */
private class TaskListItemParser : InlineParser {
    override fun trigger(): ByteArray = byteArrayOf('['.b)

    override fun parse(parent: Node, block: Reader, pc: Context): Node? {
        // Given AST structure must be like
        // - List
        //   - ListItem         : parent.Parent
        //     - Paragraph      : parent
        //       (current line)
        val grandParent = parent.parent
        if (grandParent == null || grandParent.firstChild !== parent) return null

        if (parent.hasChildren()) return null

        val listItem = grandParent as? ListItem ?: return null
        if (listItem.attribute(TASK_STATUS_ATTRIBUTE_NAME) != null) return null
        val (line, _) = block.peekLine()
        if (line == null) return null
        val end = scanTaskCheckbox(line)
        if (end < 0) return null
        val value = line[1]
        block.advance(end)
        val checked = value == 'x'.b || value == 'X'.b
        if (checked) {
            listItem.setAttribute(TASK_STATUS_ATTRIBUTE_NAME, newMultiLineValueFromString(TaskStatusCompleted.value, IdentityDecoder))
        } else {
            listItem.setAttribute(TASK_STATUS_ATTRIBUTE_NAME, newMultiLineValueFromString(TaskStatusActive.value, IdentityDecoder))
        }
        return Nil
    }
}

private val defaultTaskListItemParser: InlineParser = TaskListItemParser()

class TaskListItemHTMLRendererConfig {
    internal var xhtml = false
    internal var isInTightBlockFunc: IsInTightBlockFunc? = null
}

/** TaskListItemHTMLRendererOption represents an option for configuring the task list item HTML renderer. */
fun interface TaskListItemHTMLRendererOption {
    fun applyTaskListItemHTMLRendererOption(c: TaskListItemHTMLRendererConfig)
}

private class TaskListItemHTMLRendererExtension(private val config: TaskListItemHTMLRendererConfig) : goktmark.renderer.html.Extension {
    private var htmlConfig: HTMLConfig? = null

    override fun rendererOptions(c: goktmark.renderer.Config): List<goktmark.renderer.html.Option> {
        val hc = c as HTMLConfig
        if (hc.xhtml) {
            config.xhtml = true
        }
        htmlConfig = hc
        return buildList {
            add(withNodeRenderers(mapOf(KindParagraph to NodeRenderer(::renderParagraph))))
            config.isInTightBlockFunc?.let { add(goktmark.renderer.html.withIsInTightBlockFunc(it)) }
        }
    }

    private fun renderInputTag(w: BufWriter, status: TaskStatus) {
        w.writeString(
            if (status == TaskStatusCompleted) "<input checked=\"\" disabled=\"\" type=\"checkbox\"" else "<input disabled=\"\" type=\"checkbox\"",
        )
        w.writeString(if (config.xhtml) " /> " else "> ")
    }

    private fun renderParagraph(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        // Determine whether this paragraph belongs to a task list item.
        val parent = n.parent
        val status = if (parent == null || parent.firstChild !== n) null else taskStatusOf(parent)

        val inTight = htmlConfig!!.paragraph.isInTightBlockFunc!!(n)

        if (status == null) {
            // Standard paragraph rendering.
            if (inTight) {
                if (!entering && n.nextSibling != null && n.firstChild != null) {
                    w.writeByte('\n'.b)
                }
                return WalkContinue
            }
            if (entering) {
                w.openTag("p", n, ParagraphAttributeFilter, source, rc)
            } else {
                w.writeString("</p>\n")
            }
            return WalkContinue
        }

        // Task paragraph rendering.
        if (inTight) {
            if (entering) {
                renderInputTag(w, status)
            } else if (n.nextSibling != null && n.firstChild != null) {
                w.writeByte('\n'.b)
            }
            return WalkContinue
        }
        if (entering) {
            w.openTag("p", n, ParagraphAttributeFilter, source, rc)
            renderInputTag(w, status)
        } else {
            w.writeString("</p>\n")
        }
        return WalkContinue
    }
}

/** NewTaskListItemHTMLRenderer returns a new html.Extension for rendering task list items. */
fun newTaskListItemHTMLRenderer(vararg opts: TaskListItemHTMLRendererOption): goktmark.renderer.html.Extension =
    TaskListItemHTMLRendererExtension(TaskListItemHTMLRendererConfig().apply { opts.forEach { it.applyTaskListItemHTMLRendererOption(this) } })

private class TaskListItemParserExtension : Extension {
    override fun parserOptions(cfg: Config): List<Option> =
        listOf(withInlineParsers(PrioritizedValue(defaultTaskListItemParser, 0)))
}

/** NewTaskListItemParser returns a new parser.Extension for parsing task list item checkboxes. */
fun newTaskListItemParser(): Extension = TaskListItemParserExtension()
