package goktmark.extension

import goktmark.ast.CodeSpan
import goktmark.ast.Document
import goktmark.ast.KindCodeSpan
import goktmark.ast.Node
import goktmark.ast.Paragraph
import goktmark.ast.WalkContinue
import goktmark.ast.WalkStatus
import goktmark.ast.walk
import goktmark.extension.ast.AlignCenter
import goktmark.extension.ast.AlignLeft
import goktmark.extension.ast.AlignNone
import goktmark.extension.ast.AlignRight
import goktmark.extension.ast.Alignment
import goktmark.extension.ast.KindTable
import goktmark.extension.ast.KindTableBody
import goktmark.extension.ast.KindTableCell
import goktmark.extension.ast.KindTableHeader
import goktmark.extension.ast.KindTableRow
import goktmark.extension.ast.Table
import goktmark.extension.ast.TableBody
import goktmark.extension.ast.TableCell
import goktmark.extension.ast.TableHeader
import goktmark.extension.ast.TableRow
import goktmark.parser.ASTTransformer
import goktmark.parser.Config
import goktmark.parser.Context
import goktmark.parser.Extension
import goktmark.parser.Option
import goktmark.parser.ParagraphTransformer
import goktmark.parser.newContextKey
import goktmark.parser.withASTTransformers
import goktmark.parser.withParagraphTransformers
import goktmark.renderer.html.GlobalAttributeFilter
import goktmark.renderer.html.NodeRenderer
import goktmark.renderer.html.openTag
import goktmark.renderer.html.renderAttributes
import goktmark.renderer.html.withNodeRenderers
import goktmark.text.IdentityDecoder
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.text.newMultiLineValueFromString
import goktmark.util.BufWriter
import goktmark.util.BytesFilter
import goktmark.util.CopyOnWriteBuffer
import goktmark.util.PrioritizedValue
import goktmark.util.b
import goktmark.util.indentWidth
import goktmark.util.isBlank
import goktmark.util.isSpace
import goktmark.util.trimLeftSpace
import goktmark.util.trimRightSpace
import goktmark.renderer.html.Config as HTMLConfig

/** The cells with an escaped pipe inside a code span, an `ArrayList<EscapedPipeCell>` (upstream: `[]*escapedPipeCell`). */
private val escapedPipeCellListKey = newContextKey()

private class EscapedPipeCell(
    val cell: TableCell,
    val pos: ArrayList<Int>,
    var transformed: Boolean,
)

/** TableCellAlignMethod indicates how table cells are aligned in HTML format. */
value class TableCellAlignMethod(val id: Int)

/** TableCellAlignDefault renders alignments by default method. With XHTML, alignments are rendered as an align attribute. With HTML5, alignments are rendered as a style attribute. */
val TableCellAlignDefault = TableCellAlignMethod(0)

/** TableCellAlignAttribute renders alignments as an align attribute. */
val TableCellAlignAttribute = TableCellAlignMethod(1)

/** TableCellAlignStyle renders alignments as a style attribute. */
val TableCellAlignStyle = TableCellAlignMethod(2)

/** TableCellAlignNone does not care about alignments. If you using classes or other styles, you can add these attributes in an ASTTransformer. */
val TableCellAlignNone = TableCellAlignMethod(3)

class TableHTMLRendererConfig {
    internal var xhtml = false
    internal var tableCellAlignMethod = TableCellAlignDefault
}

/** TableHTMLRendererOption is a functional option for the table HTML renderer extension. */
fun interface TableHTMLRendererOption {
    fun applyTableHTMLRendererOption(c: TableHTMLRendererConfig)
}

/** WithTableCellAlignMethod is a functional option that indicates how table cells are aligned in HTML format. */
fun withTableCellAlignMethod(a: TableCellAlignMethod) = TableHTMLRendererOption { c -> c.tableCellAlignMethod = a }

private fun isTableDelim(bs: ByteArray): Boolean {
    val (w, _) = indentWidth(bs, 0)
    return w <= 3 && bs.all { isSpace(it) || it == '-'.b || it == '|'.b || it == ':'.b } && !bs.all { it == '-'.b }
}

/** The alignment of a delimiter column, or null (upstream's `ok == false`). */
private fun classifyTableDelim(column: ByteArray): Alignment? {
    var col = trimLeftSpace(column)
    col = trimRightSpace(col)
    val left = col.size > 0 && col[0] == ':'.b
    if (left) {
        col = col.view(1)
    }
    val right = col.size > 0 && col[col.size - 1] == ':'.b
    if (right) {
        col = col.view(0, col.size - 1)
    }
    if (col.isEmpty() || !col.all { it == '-'.b }) return null
    return when {
        left && right -> AlignCenter
        left -> AlignLeft
        right -> AlignRight
        else -> AlignNone
    }
}

private class TableParagraphTransformer : ParagraphTransformer {
    override fun transform(node: Paragraph, reader: Reader, pc: Context) {
        val count = node.sourceLen()
        if (count < 2) return
        val lines = node.sourceList()!!
        for (i in 1 until count) {
            val alignments = parseDelimiter(lines.bytes(i, reader.source())) ?: continue
            val header = parseRow(lines[i - 1], alignments, true, reader, pc)
            if (alignments.size != header.childCount()) return
            val table = Table()
            table.setPos(header.pos())
            val tableHeader = TableHeader()
            tableHeader.setPos(header.pos())
            var c = header.firstChild
            while (c != null) {
                val next = c.nextSibling
                header.removeChild(c)
                tableHeader.appendChild(c)
                c = next
            }
            table.appendChild(tableHeader)
            var body: TableBody? = null
            for (j in i + 1 until count) {
                if (body == null) {
                    body = TableBody()
                    body.setPos(lines.start(j))
                    table.appendChild(body)
                }
                body.appendChild(parseRow(lines[j], alignments, false, reader, pc))
            }
            node.setSource((0 until i - 1).map { node.sourceAt(it) })
            node.parent!!.insertAfter(node, table)
            if (node.sourceLen() == 0) {
                node.parent!!.removeChild(node)
            } else {
                val last = node.sourceAt(i - 2)
                // trim last newline(\n)
                node.setSourceAt(i - 2, Segment(last.start, last.stop - 1, last.padding, last.forceNewline))
            }
            // remaining lines have been consumed by the table
            return
        }
    }

    private fun parseRow(npos: Segment, alignments: List<Alignment>, isHeader: Boolean, reader: Reader, pc: Context): TableRow {
        val source = reader.source()
        val segment = npos.trimLeftSpace(source).trimRightSpace(source)
        val line = segment.bytes(source)
        var pos = 0
        var limit = line.size
        val row = TableRow()
        row.setPos(npos.start)
        if (line.size > 0 && line[pos] == '|'.b) {
            pos++
        }
        if (line.size > 0 && line[limit - 1] == '|'.b) {
            limit--
        }
        var i = 0
        while (pos < limit) {
            var alignment = AlignNone
            if (i >= alignments.size) {
                if (!isHeader) return row
            } else {
                alignment = alignments[i]
            }

            var escapedCell: EscapedPipeCell? = null
            val node = TableCell(alignment)
            node.setPos(npos.start + pos - npos.padding)
            var hasBacktick = false
            var closure = pos
            while (closure < limit) {
                if (line[closure] == '`'.b) {
                    hasBacktick = true
                }
                if (line[closure] == '|'.b) {
                    if (closure == 0 || line[closure - 1] != '\\'.b) {
                        break
                    } else if (hasBacktick) {
                        if (escapedCell == null) {
                            escapedCell = EscapedPipeCell(node, ArrayList(), false)
                            @Suppress("UNCHECKED_CAST")
                            val escapedList = pc.computeIfAbsent(escapedPipeCellListKey) { ArrayList<EscapedPipeCell>() } as ArrayList<EscapedPipeCell>
                            escapedList.add(escapedCell)
                        }
                        escapedCell.pos.add(segment.start + closure - 1)
                    }
                }
                closure++
            }
            node.appendSource(Segment(segment.start + pos, segment.start + closure).trimLeftSpace(source).trimRightSpace(source))
            row.appendChild(node)
            pos = closure + 1
            i++
        }
        while (i < alignments.size) {
            row.appendChild(TableCell(alignments[i]))
            i++
        }
        return row
    }

    private fun parseDelimiter(line: ByteArray): List<Alignment>? {
        if (!isTableDelim(line)) return null
        val cols = go.bytes.split(line, PIPE)
        val from = if (isBlank(cols[0])) 1 else 0
        val to = if (cols.size > from && isBlank(cols[cols.size - 1])) cols.size - 1 else cols.size
        return (from until to).map { classifyTableDelim(cols[it]) ?: return null }
    }
}

private val PIPE = byteArrayOf('|'.b)

private val defaultTableParagraphTransformer: ParagraphTransformer = TableParagraphTransformer()

private class TableASTTransformer : ASTTransformer {
    override fun transform(node: Document, reader: Reader, pc: Context) {
        @Suppress("UNCHECKED_CAST")
        val lst = pc.get(escapedPipeCellListKey) as ArrayList<EscapedPipeCell>? ?: return
        pc.set(escapedPipeCellListKey, null)
        for (v in lst) {
            if (v.transformed) continue
            walk(v.cell) { n, entering ->
                if (entering && n.kind == KindCodeSpan) {
                    val cs = n as CodeSpan
                    val raw = cs.value.value(reader.source())
                    cs.value = newMultiLineValueFromString(go.strings.replaceAll(raw, "\\|", "|"), IdentityDecoder)
                    v.transformed = true
                }
                WalkContinue
            }
        }
    }
}

private val defaultTableASTTransformer: ASTTransformer = TableASTTransformer()

private class TableHTMLRendererExtension(private val config: TableHTMLRendererConfig) : goktmark.renderer.html.Extension {
    override fun rendererOptions(c: goktmark.renderer.Config): List<goktmark.renderer.html.Option> {
        if ((c as HTMLConfig).xhtml) {
            config.xhtml = true
        }
        return listOf(
            withNodeRenderers(
                mapOf(
                    KindTable to NodeRenderer(::renderTable),
                    KindTableHeader to NodeRenderer(::renderTableHeader),
                    KindTableBody to NodeRenderer { w, _, _, entering, _ -> renderTableBody(w, entering) },
                    KindTableRow to NodeRenderer(::renderTableRow),
                    KindTableCell to NodeRenderer(::renderTableCell),
                ),
            ),
        )
    }

    private fun renderTable(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (entering) {
            w.openTag("table", n, TableAttributeFilter, source, rc, "\n")
        } else {
            w.writeString("</table>\n")
        }
        return WalkContinue
    }

    private fun renderTableHeader(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (entering) {
            w.openTag("thead", n, TableHeaderAttributeFilter, source, rc, "\n")
            w.writeString("<tr>\n") // Header <tr> has no separate handle
        } else {
            w.writeString("</tr>\n")
            w.writeString("</thead>\n")
        }
        return WalkContinue
    }

    private fun renderTableBody(w: BufWriter, entering: Boolean): WalkStatus {
        w.writeString(if (entering) "<tbody>\n" else "</tbody>\n")
        return WalkContinue
    }

    private fun renderTableRow(w: BufWriter, source: ByteArray, n: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        if (entering) {
            w.openTag("tr", n, TableRowAttributeFilter, source, rc, "\n")
        } else {
            w.writeString("</tr>\n")
        }
        return WalkContinue
    }

    private fun renderTableCell(w: BufWriter, source: ByteArray, node: Node, entering: Boolean, rc: goktmark.renderer.Context): WalkStatus {
        val n = node as TableCell
        val tag = if (n.parent!!.kind == KindTableHeader) "th" else "td"
        if (entering) {
            w.writeByte('<'.b)
            w.writeString(tag)
            if (n.alignment != AlignNone) {
                var amethod = config.tableCellAlignMethod
                if (amethod == TableCellAlignDefault) {
                    amethod = if (config.xhtml) TableCellAlignAttribute else TableCellAlignStyle
                }
                if (amethod == TableCellAlignAttribute) {
                    if (n.attribute("align") == null) { // Skip align render if overridden
                        w.writeString(" align=\"")
                        w.writeString(n.alignment.toString())
                        w.writeByte('"'.b)
                    }
                } else if (amethod == TableCellAlignStyle) {
                    val v = n.attribute("style")
                    var cob = CopyOnWriteBuffer(EMPTY_BYTES)
                    if (v != null) {
                        cob = CopyOnWriteBuffer(v.bytes(EMPTY_BYTES))
                        cob.appendByte(';'.b)
                    }
                    cob.appendString("text-align:" + n.alignment.toString())
                    n.setAttribute("style", newMultiLineValueFromString(cob.bytes().toGoString(), IdentityDecoder))
                }
            }
            if (n.attributes() != null) {
                renderAttributes(w, source, n, if (tag == "td") TableTdCellAttributeFilter else TableThCellAttributeFilter, rc)
            }
            w.writeByte('>'.b)
        } else {
            w.writeString("</")
            w.writeString(tag)
            w.writeString(">\n")
        }
        return WalkContinue
    }
}

private val EMPTY_BYTES = ByteArray(0)

/** NewTableHTMLRenderer returns a new html.Extension for rendering Table nodes. */
fun newTableHTMLRenderer(vararg opts: TableHTMLRendererOption): goktmark.renderer.html.Extension =
    TableHTMLRendererExtension(TableHTMLRendererConfig().apply { opts.forEach { it.applyTableHTMLRendererOption(this) } })

/**
 * TableAttributeFilter defines attribute names which table elements can have.
 *
 *   - align, bgcolor, border, cellpadding, cellspacing, frame, rules, summary, width: Deprecated.
 */
val TableAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString("align,bgcolor,border,cellpadding,cellspacing,frame,rules,summary,width")

/**
 * TableHeaderAttributeFilter defines attribute names which <thead> elements can have.
 *
 *   - align, char, charoff, valign: Deprecated since HTML4, Obsolete since HTML5
 *   - bgcolor: Not Standardized
 */
val TableHeaderAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString("align,bgcolor,char,charoff,valign")

/**
 * TableBodyAttributeFilter defines attribute names which <tbody> elements can have.
 *
 *   - align, char, charoff, valign: Deprecated since HTML4, Obsolete since HTML5
 *   - bgcolor: Not Standardized
 */
val TableBodyAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString("align,bgcolor,char,charoff,valign")

/** TableRowAttributeFilter defines attribute names which <tr> elements can have (align, bgcolor, char, charoff, valign: Obsolete since HTML5). */
val TableRowAttributeFilter: BytesFilter = GlobalAttributeFilter.extendString("align,bgcolor,char,charoff,valign")

/**
 * TableThCellAttributeFilter defines attribute names which table <th> cells can have.
 *
 *   - abbr: [OK] Contains a short abbreviated description of the cell's content [NOT OK in <td>]
 *   - align, axis, char, charoff, valign: Obsolete since HTML5
 *   - bgcolor: Not Standardized
 *   - colspan: [OK] Number of columns that the cell is to span
 *   - headers: [OK] This attribute contains a list of space-separated strings, each corresponding to the id attribute of the <th>
 *     elements that apply to this element
 *   - height, width: Deprecated since HTML4. Obsolete since HTML5
 *   - rowspan: [OK] Number of rows that the cell is to span
 *   - scope: [OK] This enumerated attribute defines the cells that the header (defined in the <th>) element relates to [NOT OK in <td>]
 */
val TableThCellAttributeFilter: BytesFilter =
    GlobalAttributeFilter.extendString("abbr,align,axis,bgcolor,char,charoff,colspan,headers,height,rowspan,scope,valign,width")

/**
 * TableTdCellAttributeFilter defines attribute names which table <td> cells can have.
 *
 *   - abbr, scope: Obsolete since HTML5. [OK in <th>]
 *   - align, axis, char, charoff, valign: Obsolete since HTML5
 *   - bgcolor: Not Standardized
 *   - colspan: [OK] Number of columns that the cell is to span
 *   - headers: [OK] This attribute contains a list of space-separated strings, each corresponding to the id attribute of the <th>
 *     elements that apply to this element
 *   - height, width: Deprecated since HTML4. Obsolete since HTML5
 *   - rowspan: [OK] Number of rows that the cell is to span
 */
val TableTdCellAttributeFilter: BytesFilter =
    GlobalAttributeFilter.extendString("abbr,align,axis,bgcolor,char,charoff,colspan,headers,height,rowspan,scope,valign,width")

private class TableParserExtension : Extension {
    override fun parserOptions(cfg: Config): List<Option> = listOf(
        withParagraphTransformers(PrioritizedValue(defaultTableParagraphTransformer, 200)),
        withASTTransformers(PrioritizedValue(defaultTableASTTransformer, 0)),
    )
}

/** NewTableParser returns a new parser.Extension for parsing GFM tables. */
fun newTableParser(): Extension = TableParserExtension()
