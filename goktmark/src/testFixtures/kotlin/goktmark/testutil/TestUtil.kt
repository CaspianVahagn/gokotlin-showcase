// Package testutil provides utilities for unit tests (port of testutil/testutil.go; a test fixture, so every package's tests see it).
package goktmark.testutil

import go.bytes.Buffer
import go.testing.T
import goktmark.parser.Parser
import goktmark.renderer.Renderer
import goktmark.util.isBlank
import goktmark.util.isHexDecimal
import goktmark.util.visualizeSpaces

/** MarkdownToStringFunc is a function type that converts markdown to HTML. */
typealias MarkdownToStringFunc = (String) -> String

/** NewMarkdownToStringFunc returns a MarkdownToStringFunc that uses the given parser and renderer. */
fun newMarkdownToStringFunc(p: Parser, r: Renderer): MarkdownToStringFunc = { source ->
    val buf = Buffer()
    val b = source.toByteArray()
    val doc = p.parse(b)
    r.render(buf, b, doc)
    buf.string()
}

/** MarkdownTestCaseOptions represents options for each test case. */
class MarkdownTestCaseOptions(val enableEscape: Boolean = false, val trim: Boolean = false)

/** MarkdownTestCase represents a test case. */
class MarkdownTestCase(
    val no: Int,
    val description: String,
    val options: MarkdownTestCaseOptions,
    val markdown: String,
    val expected: String,
)

private fun source(t: MarkdownTestCase): String {
    var ret = t.markdown
    if (t.options.trim) {
        ret = ret.trim()
    }
    if (t.options.enableEscape) return applyEscapeSequence(ret.toByteArray()).decodeToString()
    return ret
}

private fun expected(t: MarkdownTestCase): String {
    var ret = t.expected
    if (t.options.trim) {
        ret = ret.trim()
    }
    if (t.options.enableEscape) return applyEscapeSequence(ret.toByteArray()).decodeToString()
    return ret
}

private const val ATTRIBUTE_SEPARATOR = "//- - - - - - - - -//"
private const val CASE_SEPARATOR = "//= = = = = = = = = = = = = = = = = = = = = = = =//"

/**
 * Applies the JSON of an `options:` line (upstream: `(?i)\s*options:(.*)` anywhere in the line, `json.Unmarshal` into the options
 * of the previous case). Only the two booleans of MarkdownTestCaseOptions occur, so they are read by name; a key that is absent
 * keeps its value. Returns false if the line has no `options:`.
 */
private fun applyOptions(line: String, o: BooleanArray): Boolean {
    val idx = line.lowercase().indexOf("options:")
    if (idx < 0) return false
    val json = line.substring(idx + "options:".length).lowercase().replace(" ", "")
    if (json.contains("\"enableescape\":true")) {
        o[0] = true
    } else if (json.contains("\"enableescape\":false")) {
        o[0] = false
    }
    if (json.contains("\"trim\":true")) {
        o[1] = true
    } else if (json.contains("\"trim\":false")) {
        o[1] = false
    }
    return true
}

/** Reads the test cases of a file in upstream's fixture format (DoTestCaseFile without running them). */
fun readTestCaseFile(filename: String): List<MarkdownTestCase> {
    // bufio.Scanner's lines: split at '\n', a trailing '\r' dropped, no last empty line after a final '\n'
    val lines = ArrayList<String>()
    for (l in go.os.readFile(filename).decodeToString().split("\n")) {
        lines.add(if (l.endsWith("\r")) l.substring(0, l.length - 1) else l)
    }
    if (lines.size > 0 && lines[lines.size - 1] == "") {
        lines.removeAt(lines.size - 1)
    }
    val cases = ArrayList<MarkdownTestCase>()
    var k = 0
    // upstream reuses one MarkdownTestCase for the whole file: the options of a case stay for the following ones
    val options = BooleanArray(2)
    fun next(): String? = if (k < lines.size) lines[k++] else null
    while (true) {
        val header = next() ?: break
        if (isBlank(header.toByteArray())) continue
        var description = ""
        val no: Int
        if (header.contains(":")) {
            val parts = header.split(":")
            no = parts[0].trim().toInt()
            description = parts.subList(1, parts.size).joinToString(":")
        } else {
            no = header.toInt()
        }
        var line = next() ?: throw IllegalStateException("$filename: invalid case at line $k")
        if (applyOptions(line, options)) {
            line = next() ?: ""
        }
        if (line != ATTRIBUTE_SEPARATOR) throw IllegalStateException("$filename: invalid separator '$line' at line $k")
        val markdown = ArrayList<String>()
        while (true) {
            val text = next() ?: break
            if (text == ATTRIBUTE_SEPARATOR) break
            markdown.add(text)
        }
        val exp = ArrayList<String>()
        while (true) {
            val text = next() ?: break
            if (text == CASE_SEPARATOR) break
            exp.add(text)
        }
        var expectedText = exp.joinToString("\n")
        if (expectedText.length != 0) {
            expectedText = expectedText + "\n"
        }
        cases.add(MarkdownTestCase(no, description, MarkdownTestCaseOptions(options[0], options[1]), markdown.joinToString("\n"), expectedText))
    }
    return cases
}

/** DoTestCaseFile runs test cases in a given file (all of them, or those whose numbers are given). */
fun doTestCaseFile(m: MarkdownToStringFunc, filename: String, t: T, vararg no: Int) {
    val cases = ArrayList<MarkdownTestCase>()
    for (c in readTestCaseFile(filename)) {
        if (no.isEmpty() || c.no in no) {
            cases.add(c)
        }
    }
    doTestCases(m, cases, t)
}

/** DoTestCases runs a set of test cases. */
fun doTestCases(m: MarkdownToStringFunc, cases: List<MarkdownTestCase>, t: T) {
    for (testCase in cases) {
        doTestCase(m, testCase, t)
    }
}

/** DoTestCase runs a test case: the output and the expected HTML must be equal after trimming spaces at both ends (upstream's rule). */
fun doTestCase(m: MarkdownToStringFunc, testCase: MarkdownTestCase, t: T): Boolean {
    val description = if (testCase.description.length != 0) ": " + testCase.description else ""
    val out: String
    try {
        out = m(source(testCase))
    } catch (e: Exception) {
        t.error(
            "============= case ${testCase.no}$description ================\nMarkdown:\n-----------\n${source(testCase)}\n\n" +
                "Expected:\n----------\n${expected(testCase)}\n\nActual\n---------\n$e\n",
        )
        return false
    }
    if (out.trim() != expected(testCase).trim()) {
        t.error(
            "============= case ${testCase.no}$description ================\nMarkdown:\n-----------\n${source(testCase)}\n\n" +
                "Expected:\n----------\n${expected(testCase)}\n\nActual\n---------\n$out\n\nDiff\n---------\n" +
                diffPretty(expected(testCase), out),
        )
        return false
    }
    return true
}

private class Diff(val type: Int, val lines: List<String>)

private const val DIFF_REMOVED = 0
private const val DIFF_ADDED = 1
private const val DIFF_NONE = 2

private fun simpleDiffAux(v1lines: List<String>, v2lines: List<String>): List<Diff> {
    val v1index = HashMap<String, ArrayList<Int>>()
    for (i in 0 until v1lines.size) {
        v1index.getOrPut(v1lines[i]) { ArrayList() }.add(i)
    }
    var overlap = HashMap<Int, Int>()
    var v1start = 0
    var v2start = 0
    var length = 0
    for (v2pos in 0 until v2lines.size) {
        val newOverlap = HashMap<Int, Int>()
        val positions = v1index[v2lines[v2pos]] ?: ArrayList()
        for (v1pos in positions) {
            var value = 0
            if (v1pos != 0) {
                value = overlap[v1pos - 1] ?: 0
            }
            newOverlap[v1pos] = value + 1
            if (value + 1 > length) {
                length = value + 1
                v1start = v1pos - length + 1
                v2start = v2pos - length + 1
            }
        }
        overlap = newOverlap
    }
    if (length == 0) {
        val diffs = ArrayList<Diff>()
        if (v1lines.size != 0) {
            diffs.add(Diff(DIFF_REMOVED, v1lines))
        }
        if (v2lines.size != 0) {
            diffs.add(Diff(DIFF_ADDED, v2lines))
        }
        return diffs
    }
    val diffs = ArrayList<Diff>()
    diffs.addAll(simpleDiffAux(v1lines.subList(0, v1start), v2lines.subList(0, v2start)))
    diffs.add(Diff(DIFF_NONE, v2lines.subList(v2start, v2start + length)))
    diffs.addAll(simpleDiffAux(v1lines.subList(v1start + length, v1lines.size), v2lines.subList(v2start + length, v2lines.size)))
    return diffs
}

/** DiffPretty returns pretty formatted diff between given strings. */
fun diffPretty(v1: String, v2: String): String {
    val b = StringBuilder()
    for (diff in simpleDiffAux(v1.split("\n"), v2.split("\n"))) {
        val c = when (diff.type) {
            DIFF_ADDED -> "+"
            DIFF_REMOVED -> "-"
            else -> " "
        }
        for (line in diff.lines) {
            if (c != " ") {
                b.append("$c | ${visualizeSpaces(line.toByteArray()).decodeToString()}\n")
            } else {
                b.append("$c | $line\n")
            }
        }
    }
    return b.toString()
}

private fun hexValue(c: Byte): Int = when {
    c <= '9'.code.toByte() -> c - '0'.code.toByte()
    c <= 'F'.code.toByte() -> c - 'A'.code.toByte() + 10
    else -> c - 'a'.code.toByte() + 10
}

private fun applyEscapeSequence(b: ByteArray): ByteArray {
    val result = Buffer()
    var i = 0
    while (i < b.size) {
        if (b[i] == '\\'.code.toByte() && i != b.size - 1) {
            val esc = when (b[i + 1].toInt().toChar()) {
                'a' -> 7
                'b' -> 8
                'f' -> 12
                'n' -> 10
                'r' -> 13
                't' -> 9
                'v' -> 11
                '\\' -> 92
                else -> -1
            }
            if (esc >= 0) {
                result.writeByte(esc.toUByte())
                i += 2
                continue
            }
            val n = b[i + 1].toInt().toChar()
            if (n == 'x') {
                if (b.size >= i + 4 && isHexDecimal(b[i + 2]) && isHexDecimal(b[i + 3])) {
                    result.writeByte((hexValue(b[i + 2]) * 16 + hexValue(b[i + 3])).toUByte())
                    i += 4
                    continue
                }
            } else if (n == 'u' || n == 'U') {
                if (b.size > i + 2) {
                    var count = 0
                    var j = i + 2
                    while (j < b.size && isHexDecimal(b[j])) {
                        count++
                        j++
                    }
                    if (count >= 4) {
                        val digits = if (count >= 8) 8 else 4
                        var v = 0
                        for (k in i + 2 until i + 2 + digits) {
                            v = v * 16 + hexValue(b[k])
                        }
                        result.writeRune(v.toChar())
                        i += 2 + digits
                        continue
                    }
                }
            }
        }
        result.writeByte(b[i].toUByte())
        i++
    }
    return result.bytes()
}
