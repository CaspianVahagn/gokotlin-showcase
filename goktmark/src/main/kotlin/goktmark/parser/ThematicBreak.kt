package goktmark.parser

import goktmark.ast.Node
import goktmark.ast.ThematicBreak
import goktmark.text.Reader
import goktmark.util.b
import goktmark.util.indentWidth
import goktmark.util.isSpace

private class ThematicBreakParser : BlockParser {
    override fun trigger(): ByteArray = byteArrayOf('-'.b, '*'.b, '_'.b)

    override fun open(parent: Node, reader: Reader, pc: Context): Pair<Node, State>? {
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        val cache = pc.computeIfAbsent(thematicBreakCacheKey) { ThematicBreakCache() } as ThematicBreakCache
        if (cache.stop == segment.stop && cache.brk >= 0) {
            for (i in 0 until line.size) {
                if (line[i] == ' '.b || line[i] == '\t'.b) continue
                if (line[i] == cache.mark && segment.start + i < cache.brk) return null
                break
            }
        }
        val scan = scanThematicBreak(line, reader.lineOffset())
        if (scan.isBreak) {
            reader.advanceToEOL()
            return ThematicBreak() to NoChildren
        }
        if (scan.brk >= 0) {
            cache.stop = segment.stop
            cache.mark = scan.mark
            cache.brk = segment.start + scan.brk
        }
        return null
    }

    override fun continueBlock(node: Node, reader: Reader, pc: Context): State = Close

    override fun close(node: Node, reader: Reader, pc: Context) {
        // nothing to do
    }

    override fun canInterruptParagraph(): Boolean = true

    override fun canAcceptIndentedLine(): Boolean = false
}

private val defaultThematicBreakParser: BlockParser = ThematicBreakParser()

/** NewThematicBreakParser returns a new BlockParser that parses thematic breaks. */
fun newThematicBreakParser(): BlockParser = defaultThematicBreakParser

private val thematicBreakCacheKey = newContextKey()

private class ThematicBreakCache {
    var stop = 0
    var mark: Byte = 0
    var brk = -1
}

/** Upstream's four results of scanThematicBreak, a struct value in Go. */
private value class ThematicBreakScan(val isBreak: Boolean, val mark: Byte, val pos: Int, val brk: Int)

private fun scanThematicBreak(line: ByteArray, offset: Int): ThematicBreakScan {
    val (w, pos) = indentWidth(line, offset)
    if (w > 3) return ThematicBreakScan(false, 0, pos, -1)
    var mark: Byte = 0
    var count = 0
    for (i in pos until line.size) {
        val c = line[i]
        if (isSpace(c)) continue
        if (mark == 0.toByte()) {
            mark = c
            count = 1
            if (mark == '*'.b || mark == '-'.b || mark == '_'.b) continue
            return ThematicBreakScan(false, mark, pos, -1)
        }
        if (c != mark) return ThematicBreakScan(false, mark, pos, i)
        count++
    }
    return ThematicBreakScan(count > 2, mark, pos, -1)
}

internal fun isThematicBreak(line: ByteArray, offset: Int): Boolean = scanThematicBreak(line, offset).isBreak

internal val EMPTY_BYTES = ByteArray(0)
