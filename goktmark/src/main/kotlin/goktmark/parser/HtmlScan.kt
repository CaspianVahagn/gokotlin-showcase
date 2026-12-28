// html_scan.go
package goktmark.parser

import goktmark.text.Reader
import goktmark.util.b
import goktmark.util.indexByte
import goktmark.util.isAlphaNumeric
import goktmark.util.u

internal fun isAlpha(c: Byte): Boolean = c >= 'a'.b && c <= 'z'.b || c >= 'A'.b && c <= 'Z'.b

private fun lowerAscii(c: Int): Int = if (c >= 'A'.code && c <= 'Z'.code) c + ('a' - 'A') else c

internal fun hasPrefixFold(b: ByteArray, s: String): Boolean = hasPrefixFoldAt(b, 0, s)

/** hasPrefixFold(b[from:], s) without the slice. */
internal fun hasPrefixFoldAt(b: ByteArray, from: Int, s: String): Boolean {
    if (b.size - from < s.length) return false
    for (i in 0 until s.length) {
        if (lowerAscii(b[from + i].u) != lowerAscii(s[i].code)) return false
    }
    return true
}

internal fun containsFold(b: ByteArray, s: String): Boolean {
    if (s.length == 0) return true
    var i = 0
    while (i + s.length <= b.size) {
        if (hasPrefixFoldAt(b, i, s)) return true
        i++
    }
    return false
}

private fun isAttrSeparator(c: Byte): Boolean = c == ' '.b || c == '\t'.b || c == '\r'.b || c == '\n'.b

private fun isAttrNameStartByte(c: Byte): Boolean = isAlpha(c) || c == '_'.b || c == ':'.b

private fun isAttrNameByte(c: Byte): Boolean = isAlphaNumeric(c) || c == ':'.b || c == '.'.b || c == '_'.b || c == '-'.b

internal fun isUnquotedAttrValueByte(c: Byte): Boolean {
    val u = c.u
    return u > 0x20 && u < 0xff && c != '"'.b && c != '\''.b && c != '='.b && c != '<'.b && c != '>'.b && c != '`'.b
}

/** The end of the tag name that starts at [pos], or -1 (upstream: (end, ok)). */
internal fun scanTagNameBytes(line: ByteArray, pos: Int): Int {
    if (pos >= line.size || !isAlpha(line[pos])) return -1
    var end = pos + 1
    while (end < line.size && (isAlphaNumeric(line[end]) || line[end] == '-'.b)) {
        end++
    }
    return end
}

/** Upstream returns (end, hasAttr); here end, and hasAttr in [HtmlAttrScan.hasAttr]. */
internal class HtmlAttrScan {
    var hasAttr = false
}

internal fun scanHTMLAttributesBytes(line: ByteArray, start: Int, out: HtmlAttrScan): Int {
    var pos = start
    out.hasAttr = false
    while (true) {
        var i = pos
        while (i < line.size && isAttrSeparator(line[i])) {
            i++
        }
        if (i == pos || i >= line.size || !isAttrNameStartByte(line[i])) return pos
        i++
        while (i < line.size && isAttrNameByte(line[i])) {
            i++
        }
        var j = i
        while (j < line.size && isAttrSeparator(line[j])) {
            j++
        }
        if (j >= line.size || line[j] != '='.b) {
            pos = i
            out.hasAttr = true
            continue
        }
        j++
        while (j < line.size && isAttrSeparator(line[j])) {
            j++
        }
        if (j >= line.size) {
            // No value follows '=': the whole "=value" part is optional in attributePattern, so back off to the attribute name only.
            out.hasAttr = true
            return i
        }
        val q = line[j]
        if (q == '\''.b || q == '"'.b) {
            var k = j + 1
            while (k < line.size && line[k] != q) {
                k++
            }
            if (k >= line.size) {
                out.hasAttr = true
                return i // unterminated quote: back off to name only.
            }
            pos = k + 1
            out.hasAttr = true
        } else if (isUnquotedAttrValueByte(q)) {
            var k = j + 1
            while (k < line.size && isUnquotedAttrValueByte(line[k])) {
                k++
            }
            pos = k
            out.hasAttr = true
        } else {
            out.hasAttr = true
            return i // invalid value start: back off to name only.
        }
    }
}

private fun skipAttrNameBytesReader(r: Reader) {
    val (peeked, _) = r.peekLine()
    val line = peeked ?: EMPTY_BYTES
    var i = 0
    while (i < line.size && isAttrNameByte(line[i])) {
        i++
    }
    if (i > 0) {
        r.advance(i)
    }
}

private fun skipUnquotedAttrValueBytesReader(r: Reader) {
    val (peeked, _) = r.peekLine()
    val line = peeked ?: EMPTY_BYTES
    var i = 0
    while (i < line.size && isUnquotedAttrValueByte(line[i])) {
        i++
    }
    if (i > 0) {
        r.advance(i)
    }
}

private fun skipAttrSeparatorBytesReader(r: Reader): Boolean {
    var consumed = false
    while (true) {
        val (line, _) = r.peekLine()
        if (line == null) return consumed
        var i = 0
        while (i < line.size && isAttrSeparator(line[i])) {
            i++
        }
        if (i > 0) {
            r.advance(i)
            consumed = true
        }
        if (i < line.size) return consumed
    }
}

private fun skipToClosingQuoteBytesReader(r: Reader, q: Byte): Boolean {
    while (true) {
        val (line, _) = r.peekLine()
        if (line == null) return false
        val i = indexByte(line, 0, q)
        if (i >= 0) {
            r.advance(i)
            return true
        }
        r.advance(line.size)
    }
}

internal fun scanTagNameReader(r: Reader): Boolean {
    val (peeked, _) = r.peekLine()
    val line = peeked ?: EMPTY_BYTES
    val end = scanTagNameBytes(line, 0)
    if (end < 0) return false
    r.advance(end)
    return true
}

internal fun skipAttrSeparatorsReader(r: Reader) {
    while (true) {
        val (line, _) = r.peekLine()
        if (line == null) return
        var i = 0
        while (i < line.size) {
            val c = line[i]
            if (c != ' '.b && c != '\t'.b && c != '\n'.b) break
            i++
        }
        if (i > 0) {
            r.advance(i)
        }
        if (i >= line.size) continue
        if (line[i] != '\r'.b) return
        val (savedLine, savedPos) = r.position()
        r.advance(1)
        if (r.peek() != '\n'.b) {
            r.setPosition(savedLine, savedPos)
            return
        }
        r.advance(1)
    }
}

internal fun scanHTMLAttributesReader(r: Reader) {
    while (true) {
        val hasSep = skipAttrSeparatorBytesReader(r)
        if (!hasSep || !isAttrNameStartByte(r.peek())) return
        r.advance(1)
        skipAttrNameBytesReader(r)
        val (nameEndLine, nameEndPos) = r.position()
        skipAttrSeparatorBytesReader(r)
        if (r.peek() != '='.b) {
            r.setPosition(nameEndLine, nameEndPos)
            continue
        }
        r.advance(1)
        skipAttrSeparatorBytesReader(r)
        val q = r.peek()
        if (q == '\''.b || q == '"'.b) {
            r.advance(1)
            if (!skipToClosingQuoteBytesReader(r, q)) {
                r.setPosition(nameEndLine, nameEndPos)
                continue
            }
            r.advance(1)
        } else if (isUnquotedAttrValueByte(q)) {
            r.advance(1)
            skipUnquotedAttrValueBytesReader(r)
        } else {
            r.setPosition(nameEndLine, nameEndPos)
        }
    }
}
