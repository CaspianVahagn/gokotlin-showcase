package goktmark.text

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A differential test: the same scripts of reader calls that upstream's text package ran (a Go program wrote READER_GOLDEN: the
 * state of the reader after every call). The scripts exercise tabs, padding, blank lines, the end of the input, saved
 * positions, ResetPosition and ValueBetween for the Reader and for the BlockReader.
 */
class ReaderTraceTest {
    private var saveLine = 0
    private var saveSeg = Segment(0, 0)

    private fun esc(s: String): String = s.replace("\t", "\\t").replace("\n", "\\n")

    private fun state(r: Reader): String {
        val (line, seg) = r.position()
        val (pl, _) = r.peekLine()
        val pc = r.precedingCharacter()
        val peek = r.peek().toInt() and 0xff
        return "line=$line seg=${seg.start},${seg.stop},${seg.padding},${seg.forceNewline} off=${r.lineOffset()} peek=$peek " +
            "blank=${r.isBlankLine()} pl=${esc(if (pl == null) "" else pl.decodeToString())} prec=${pc.code}"
    }

    private fun run(r: Reader, ops: String, out: ArrayList<String>) {
        for (op in ops.split(" ")) {
            val name = op.substringBefore(":")
            val args = if (op.contains(":")) op.substringAfter(":").split(",").map { it.toInt() } else emptyList()
            when (name) {
                "adv" -> r.advance(args[0])
                "advpad" -> r.advanceAndSetPadding(args[0], args[1])
                "pad" -> r.setPadding(args[0])
                "eol" -> r.advanceToEOL()
                "line" -> r.advanceLine()
                "spaces" -> {
                    val (seg, n, ok) = r.skipSpaces()
                    out.add("spaces ${seg.start},${seg.stop},${seg.padding},${seg.forceNewline} n=$n ok=$ok")
                }
                "blanks" -> {
                    val (seg, n, ok) = r.skipBlankLines()
                    out.add("blanks ${seg.start},${seg.stop},${seg.padding},${seg.forceNewline} n=$n ok=$ok")
                }
                "save" -> {
                    val (l, s) = r.position()
                    saveLine = l
                    saveSeg = s
                }
                "restore" -> r.setPosition(saveLine, saveSeg)
                "reset" -> r.resetPosition()
                "between" -> out.add("between " + esc(r.valueBetween(args[0], args[1]).str(r.source())))
            }
            out.add("$op -> ${state(r)}")
        }
    }

    @Test
    fun readersFollowUpstream() {
        val out = ArrayList<String>()
        val src = "ab\tc\n  \tdef\n\nxyz  \n\t\tlast\nno newline"
        out.add("== reader")
        run(
            newReader(src.toByteArray(), newDecoder()),
            "adv:1 adv:1 adv:1 adv:1 eol line adv:2 adv:1 spaces adv:1 pad:2 adv:1 advpad:1,3 adv:2 line blanks adv:2 save eol " +
                "restore adv:1 spaces eol adv:1 line adv:1 pad:1 pad:0 adv:100 eol line adv:3 between:2,9 reset adv:3 between:0,4",
            out,
        )
        out.add("== reader2")
        run(newReader("  \n\n\nfoo\n".toByteArray(), newDecoder()), "blanks spaces blanks adv:1 line line line line", out)
        out.add("== block")
        val bsrc = "> aa\n>\tb\n> \n  cc dd\n\t\tee"
        val segs = listOf(
            Segment(2, 5),
            Segment(6, 9, 2),
            Segment(11, 12),
            Segment(14, 20),
            Segment(22, 24, 3, true),
        )
        val br = newBlockReader(bsrc.toByteArray(), segs, newDecoder())
        run(
            br,
            "adv:1 adv:1 line adv:1 adv:1 eol line spaces adv:2 line adv:1 reset adv:3 pad:1 adv:1 between:3,16 save adv:2 " +
                "restore blanks adv:1 adv:1",
            out,
        )
        out.add("== block reset")
        br.reset(listOf(Segment(0, 5), Segment(5, 10)))
        run(br, "adv:1 spaces advpad:1,2 adv:3 line adv:2", out)
        assertEquals(READER_GOLDEN.trim(), out.joinToString("\n"))
    }
}

private val READER_GOLDEN = """
== reader
adv:1 -> line=0 seg=1,5,0,false off=1 peek=98 blank=false pl=b\tc\n prec=97
adv:1 -> line=0 seg=2,5,0,false off=2 peek=9 blank=false pl=\tc\n prec=98
adv:1 -> line=0 seg=3,5,0,false off=4 peek=99 blank=false pl=c\n prec=9
adv:1 -> line=0 seg=4,5,0,false off=5 peek=10 blank=true pl=\n prec=99
eol -> line=0 seg=4,5,0,false off=5 peek=10 blank=true pl=\n prec=99
line -> line=1 seg=5,12,0,false off=0 peek=32 blank=false pl=  \tdef\n prec=10
adv:2 -> line=1 seg=7,12,0,false off=2 peek=9 blank=false pl=\tdef\n prec=32
adv:1 -> line=1 seg=8,12,0,false off=4 peek=100 blank=false pl=def\n prec=9
spaces 9,12,0,false n=0 ok=true
spaces -> line=1 seg=8,12,0,false off=4 peek=100 blank=false pl=def\n prec=9
adv:1 -> line=1 seg=9,12,0,false off=5 peek=101 blank=false pl=ef\n prec=100
pad:2 -> line=1 seg=9,12,2,false off=3 peek=32 blank=false pl=ef\n prec=100
adv:1 -> line=1 seg=9,12,1,false off=4 peek=32 blank=false pl= ef\n prec=100
advpad:1,3 -> line=1 seg=9,12,3,false off=2 peek=32 blank=false pl=   ef\n prec=100
adv:2 -> line=1 seg=9,12,1,false off=4 peek=32 blank=false pl= ef\n prec=100
line -> line=2 seg=12,13,0,false off=0 peek=10 blank=true pl=\n prec=10
blanks 13,19,0,false n=1 ok=true
blanks -> line=3 seg=13,19,0,false off=0 peek=120 blank=false pl=xyz  \n prec=10
adv:2 -> line=3 seg=15,19,0,false off=2 peek=122 blank=false pl=z  \n prec=121
save -> line=3 seg=15,19,0,false off=2 peek=122 blank=false pl=z  \n prec=121
eol -> line=3 seg=18,19,0,false off=5 peek=10 blank=true pl=\n prec=32
restore -> line=3 seg=15,19,0,false off=2 peek=122 blank=false pl=\n prec=121
adv:1 -> line=3 seg=16,19,0,false off=3 peek=32 blank=true pl=  \n prec=122
spaces 22,26,0,false n=5 ok=true
spaces -> line=4 seg=21,26,0,false off=8 peek=108 blank=false pl=last\n prec=9
eol -> line=4 seg=25,26,0,false off=12 peek=10 blank=true pl=\n prec=116
adv:1 -> line=5 seg=26,36,0,false off=0 peek=110 blank=false pl=no newline prec=10
line -> line=5 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
adv:1 -> line=5 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
pad:1 -> line=5 seg=36,36,1,false off=-1 peek=255 blank=true pl= prec=101
pad:0 -> line=5 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
adv:100 -> line=5 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
eol -> line=5 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
line -> line=5 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
adv:3 -> line=5 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
between \tc\n  \td
between:2,9 -> line=5 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
reset -> line=-1 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
adv:3 -> line=-1 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
between ab\tc
between:0,4 -> line=-1 seg=36,36,0,false off=0 peek=255 blank=true pl= prec=101
== reader2
blanks 5,9,0,false n=3 ok=true
blanks -> line=3 seg=5,9,0,false off=0 peek=102 blank=false pl=foo\n prec=10
spaces 6,9,0,false n=0 ok=true
spaces -> line=3 seg=5,9,0,false off=0 peek=102 blank=false pl=foo\n prec=10
blanks 5,9,0,false n=0 ok=true
blanks -> line=3 seg=5,9,0,false off=0 peek=102 blank=false pl=foo\n prec=10
adv:1 -> line=3 seg=6,9,0,false off=1 peek=111 blank=false pl=oo\n prec=102
line -> line=3 seg=9,9,0,false off=0 peek=255 blank=true pl= prec=10
line -> line=3 seg=9,9,0,false off=0 peek=255 blank=true pl= prec=10
line -> line=3 seg=9,9,0,false off=0 peek=255 blank=true pl= prec=10
line -> line=3 seg=9,9,0,false off=0 peek=255 blank=true pl= prec=10
== block
adv:1 -> line=0 seg=3,5,0,false off=1 peek=97 blank=false pl=a\n prec=97
adv:1 -> line=0 seg=4,5,0,false off=2 peek=10 blank=true pl=\n prec=97
line -> line=1 seg=6,9,2,false off=-2 peek=32 blank=false pl=  \tb\n prec=32
adv:1 -> line=1 seg=6,9,1,false off=-1 peek=32 blank=false pl= \tb\n prec=32
adv:1 -> line=1 seg=6,9,0,false off=0 peek=9 blank=false pl=\tb\n prec=62
eol -> line=1 seg=8,9,0,false off=5 peek=10 blank=true pl=\n prec=98
line -> line=2 seg=11,12,0,false off=0 peek=10 blank=true pl=\n prec=32
spaces 15,20,0,false n=1 ok=true
spaces -> line=3 seg=14,20,0,false off=0 peek=99 blank=false pl=cc dd\n prec=32
adv:2 -> line=3 seg=16,20,0,false off=2 peek=32 blank=false pl= dd\n prec=99
line -> line=4 seg=22,24,3,true off=-3 peek=32 blank=false pl=   ee\n prec=32
adv:1 -> line=4 seg=22,24,2,true off=-2 peek=32 blank=false pl=  ee\n prec=32
reset -> line=0 seg=2,5,0,false off=0 peek=97 blank=false pl=aa\n prec=10
adv:3 -> line=1 seg=6,9,2,false off=-2 peek=32 blank=false pl=  \tb\n prec=32
pad:1 -> line=1 seg=6,9,1,false off=-1 peek=32 blank=false pl= \tb\n prec=32
adv:1 -> line=1 seg=6,9,0,false off=0 peek=9 blank=false pl=\tb\n prec=62
between a\n\tb\n\ncc
between:3,16 -> line=1 seg=6,9,0,false off=0 peek=9 blank=false pl=\tb\n prec=62
save -> line=1 seg=6,9,0,false off=0 peek=9 blank=false pl=\tb\n prec=62
adv:2 -> line=1 seg=8,9,0,false off=5 peek=10 blank=true pl=\n prec=98
restore -> line=1 seg=6,9,0,false off=0 peek=9 blank=false pl=\tb\n prec=62
blanks 6,9,0,false n=0 ok=true
blanks -> line=1 seg=6,9,0,false off=0 peek=9 blank=false pl=\tb\n prec=62
adv:1 -> line=1 seg=7,9,0,false off=4 peek=98 blank=false pl=b\n prec=9
adv:1 -> line=1 seg=8,9,0,false off=5 peek=10 blank=true pl=\n prec=98
== block reset
adv:1 -> line=0 seg=1,5,0,false off=1 peek=32 blank=false pl= aa\n prec=62
spaces 3,5,0,false n=1 ok=true
spaces -> line=0 seg=2,5,0,false off=2 peek=97 blank=false pl=aa\n prec=32
advpad:1,2 -> line=0 seg=3,5,2,false off=1 peek=32 blank=false pl=  a\n prec=32
adv:3 -> line=0 seg=4,5,0,false off=4 peek=10 blank=true pl=\n prec=97
line -> line=1 seg=5,10,0,false off=0 peek=62 blank=false pl=>\tb\n> prec=10
adv:2 -> line=1 seg=7,10,0,false off=4 peek=98 blank=false pl=b\n> prec=9
"""
