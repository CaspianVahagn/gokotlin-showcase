package goktmark.parser

import goktmark.ast.Attribute
import goktmark.text.EOF
import goktmark.text.Index
import goktmark.text.MultiLineValue
import goktmark.text.Reader
import goktmark.text.Segment
import goktmark.text.ValueBuilder
import goktmark.text.newMultiLineValueFromIndex
import goktmark.text.newMultiLineValueFromString
import goktmark.util.b
import goktmark.util.isPunct
import goktmark.util.isSpace
import goktmark.util.u

/**
 * ParseAttributes parses attributes into a list of ast.Attribute.
 * ParseAttributes returns the parsed attributes if it could parse attributes, otherwise null (upstream: (nil, false)).
 */
fun parseAttributes(reader: Reader): List<Attribute>? {
    val (savedLine, savedPosition) = reader.position()
    reader.skipSpaces()
    if (reader.peek() != '{'.b) {
        reader.setPosition(savedLine, savedPosition)
        return null
    }
    reader.advance(1)
    val attrs = ArrayList<Attribute>()
    while (true) {
        if (reader.peek() == '}'.b) {
            reader.advance(1)
            return attrs
        }
        if (reader.peek() == EOF) return null
        val attr = parseAttribute(reader)
        if (attr == null) {
            reader.setPosition(savedLine, savedPosition)
            return null
        }
        if (attr.name == "class") {
            var updated = false
            for (a in attrs) {
                if (a.name == "class") {
                    val existing = a.value.str(reader.source())
                    val newVal = attr.value.str(reader.source())
                    a.value = newMultiLineValueFromString("$existing $newVal", reader.decoder())
                    updated = true
                    break
                }
            }
            if (!updated) {
                attrs.add(attr)
            }
        } else {
            attrs.add(attr)
        }
        reader.skipSpaces()
    }
}

private fun parseAttribute(reader: Reader): Attribute? {
    reader.skipSpaces()
    var c = reader.peek()
    if (c == '#'.b || c == '.'.b) {
        reader.advance(1)
        val (peeked, segment) = reader.peekLine()
        val line = peeked ?: EMPTY_BYTES
        var i = 0
        while (i < line.size && !isSpace(line[i]) &&
            (!isPunct(line[i]) || line[i] == '_'.b || line[i] == '-'.b || line[i] == ':'.b || line[i] == '.'.b)
        ) {
            i++
        }
        if (i == 0) return null
        val name = if (c == '#'.b) "id" else "class"
        reader.advance(i)
        return Attribute(name, newMultiLineValueFromIndex(Index(segment.start, segment.start + i), reader.decoder()))
    }
    val (line, segment) = reader.peekLine()
    if (line == null || line.size == 0) return null
    c = line[0]
    if (invalidHTMLAttributeNameByte[c.u]) return null
    var i = 0
    while (i < line.size) {
        c = line[i]
        if (invalidHTMLAttributeNameByte[c.u]) break
        i++
    }
    val name = line.unsafeString(0, i)
    reader.advance(i)
    reader.skipSpaces()
    c = reader.peek()
    if (c != '='.b) return Attribute(name, newMultiLineValueFromIndex(Index(segment.start, segment.start + i), reader.decoder()))
    reader.advance(1)
    reader.skipSpaces()
    val value = parseAttributeValue(reader) ?: return null
    return Attribute(name, value)
}

private fun parseAttributeValue(reader: Reader): MultiLineValue? {
    reader.skipSpaces()
    return when (reader.peek()) {
        EOF -> null
        '"'.b -> parseAttributeQuoted(reader, '"'.b)
        '\''.b -> parseAttributeQuoted(reader, '\''.b)
        else -> parseAttributeUnquoted(reader)
    }
}

private fun parseAttributeQuoted(reader: Reader, q: Byte): MultiLineValue? {
    reader.advance(1) // skip "/'
    val lines = ArrayList<Segment>()
    while (true) {
        val (line, segment) = reader.peekLine()
        if (line == null || line.size == 0) break

        var i = 0
        var offset = 0
        while (i < line.size) {
            if (line[i] == q) {
                offset = 1
                break
            }
            i++
        }

        reader.advance(i + offset)
        lines.add(Segment(segment.start, segment.start + i, segment.padding))
        if (offset == 1) {
            val b = ValueBuilder()
            b.decoder(reader.decoder())
            for (l in lines) {
                b.addSegment(l)
            }
            return b.buildMultiLine()
        }
    }
    return null
}

private fun parseAttributeUnquoted(reader: Reader): MultiLineValue {
    val (peeked, segment) = reader.peekLine()
    val line = peeked ?: EMPTY_BYTES
    var i = 0
    while (i < line.size) {
        val c = line[i]
        if (isSpace(c) || c == '}'.b) break
        // ", \, >, <, =, `, and ' are not allowed in unquoted HTML attribute values.
        // But most of implementations ignore this rule, so we also ignore it.
        i++
    }
    reader.advance(i)
    return newMultiLineValueFromIndex(Index(segment.start, segment.start + i), reader.decoder())
}

private val invalidHTMLAttributeNameByte: BooleanArray = BooleanArray(256).also {
    // ASCII whitespace / control characters.
    for (i in 0..0x20) {
        it[i] = true
    }
    it[0x7f] = true

    // Forbidden characters.
    for (c in "\"'<>/=}") {
        it[c.code] = true
    }
}
