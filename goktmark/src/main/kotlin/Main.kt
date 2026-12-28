// goktmark converts Markdown to HTML with the gokotlin port of goldmark v2.2.0.
//
//     goktmark [flags] [file]      reads stdin without a file, writes HTML to stdout
//     goktmark -bench N [file]     converts the input N times in-process and prints one line:
//                                  bytes=<input size> n=<N> ns/op=<ns per conversion> MB/s=<input MB per second> allocs/op=<mallocs per conversion> B/op=<bytes allocated per conversion>
//
// The flag set and the bench line are those of tools/goldmark-ref (the upstream goldmark): scripts/parity.sh diffs the HTML of
// both and scripts/bench.sh compares the bench lines. A bench conversion is parse + render into a reused buffer (the parser and the
// renderer are built once); one extra conversion before the measured ones is not counted. MB is 10^6 bytes.

import go.bytes.Buffer
import go.flag.arg
import go.flag.boolVar
import go.flag.intVar
import go.flag.nArg
import go.flag.parse
import go.fmt.fprintln
import go.fmt.printf
import go.os.exit
import go.os.stderr
import go.runtime.MemStats
import go.runtime.readMemStats
import go.time.now
import go.time.since
import goktmark.Markdown
import goktmark.markdown

fun main() {
    var unsafe = false
    var xhtml = false
    var hardwraps = false
    var gfm = false
    var footnote = false
    var deflist = false
    var typographer = false
    var autoheadingid = false
    var attribute = false
    var bench = 0
    boolVar(unsafe, "unsafe", false, "render raw HTML and dangerous URLs")
    boolVar(xhtml, "xhtml", false, "render <br /> and <hr /> (XHTML) instead of <br> and <hr>")
    boolVar(hardwraps, "hardwraps", false, "render soft line breaks as <br>")
    boolVar(gfm, "gfm", false, "GitHub Flavored Markdown: table, strikethrough, linkify, task list")
    boolVar(footnote, "footnote", false, "footnote extension")
    boolVar(deflist, "deflist", false, "definition list extension")
    boolVar(typographer, "typographer", false, "typographer extension")
    boolVar(autoheadingid, "autoheadingid", false, "automatic heading ids")
    boolVar(attribute, "attribute", false, "custom attributes {#id .class key=value}")
    intVar(bench, "bench", 0, "convert the input N times in-process and print the statistics line")
    parse()

    val input: ByteArray
    try {
        input = when (nArg()) {
            0 -> go.io.readAll(go.os.stdin)
            1 -> go.os.readFile(arg(0))
            else -> {
                fprintln(stderr, "usage: goktmark [flags] [file]")
                exit(2)
                return
            }
        }
    } catch (e: Exception) {
        fprintln(stderr, e.message)
        exit(1)
        return
    }

    val md = markdown {
        parser {
            this.attribute = attribute
            autoHeadingID = autoheadingid
        }
        html {
            this.unsafe = unsafe
            this.xhtml = xhtml
            hardWraps = hardwraps
        }
        if (gfm) gfm()
        if (footnote) footnote()
        if (deflist) definitionList()
        if (typographer) typographer()
    }

    try {
        if (bench > 0) {
            runBench(md, input, bench)
            return
        }
        val out = Buffer()
        md.convert(input, out)
        go.os.stdout.write(out.bytes())
    } catch (e: Exception) {
        fprintln(stderr, e.message)
        exit(1)
    }
}

private fun Markdown.convertInto(out: Buffer, source: ByteArray) {
    out.reset()
    convert(source, out)
}

private fun runBench(md: Markdown, input: ByteArray, n: Int) {
    val out = Buffer()
    md.convertInto(out, input)
    val before = MemStats()
    val after = MemStats()
    go.runtime.gc()
    readMemStats(before)
    val start = now()
    repeat(n) {
        md.convertInto(out, input)
    }
    val elapsed = since(start)
    readMemStats(after)
    val nsPerOp = elapsed.nanoseconds() / n
    val mbPerSec = input.size.toDouble() * n.toDouble() / elapsed.seconds() / 1e6
    printf(
        "bytes=%d n=%d ns/op=%d MB/s=%.2f allocs/op=%d B/op=%d\n",
        input.size, n, nsPerOp, mbPerSec,
        (after.mallocs - before.mallocs) / n.toULong(), (after.totalAlloc - before.totalAlloc) / n.toULong(),
    )
}
