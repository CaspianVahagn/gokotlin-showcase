package goktmark.text

import go.bytes.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A differential test for Value, Lines and Segment: a Go program ran the same calls against upstream's text package and wrote VALUE_GOLDEN.
 * (One case of the Go program is not here: a MultiLineValue made from a nil slice of indices, which Kotlin cannot pass.)
 */
class ValueTraceTest {
    private val src = "foo &amp; bar\n  baz\\*\n\tqux  \n   \nend".toByteArray()

    private fun esc(s: String): String = s.replace("\t", "\\t").replace("\n", "\\n")

    private fun show(out: ArrayList<String>, name: String, v: Value) {
        val buf = Buffer()
        val n = v.writeTo(buf, src)
        val idx = "[" + v.indices().joinToString(" ") { "${it.start}-${it.stop}" } + "]"
        out.add(
            "$name: value=${esc(v.value(src))} str=${esc(v.str(src))} bytes=${esc(v.bytes(src).decodeToString())} owned=${v.isOwned()} " +
                "empty=${v.isEmpty()} index=${v.index().start}-${v.index().stop} indices=$idx writeTo=${esc(buf.toString())} n=$n err=<nil>",
        )
    }

    private fun showLines(out: ArrayList<String>, name: String, l: Lines) {
        val buf = Buffer()
        val n = l.writeTo(buf, src)
        out.add(
            "$name: bytes=${esc(l.bytes(src).decodeToString())} str=${esc(l.str(src))} owned=${l.isOwned()} " +
                "writeTo=${esc(buf.toString())} n=$n err=<nil>",
        )
    }

    private fun f(s: Segment): String = "${s.start},${s.stop},${s.padding},${s.forceNewline}"

    @Test
    fun valuesFollowUpstream() {
        val d = newDecoder()
        val out = ArrayList<String>()
        out.add("== values")
        show(out, "single idx", newSingleLineValueFromIndex(Index(0, 13), d))
        show(out, "single idx nodecoder", newSingleLineValueFromIndex(Index(4, 9), null))
        show(out, "single owned", newSingleLineValueFromString("x &amp; \\* y", d))
        show(out, "single owned empty", newSingleLineValueFromString("", d))
        show(out, "single zero", SingleLineValue())
        show(out, "single seg", newSingleLineValueFromSegment(Segment(14, 22, 2), d))
        show(out, "single empty idx", newSingleLineValueFromIndex(Index(5, 5), d))
        show(out, "single withstop", newSingleLineValueFromIndex(Index(0, 13), d).withStop(8))
        show(out, "multi idx", newMultiLineValueFromIndex(Index(14, 22), d))
        show(out, "multi contiguous", newMultiLineValueFromIndices(listOf(Index(0, 4), Index(4, 13)), d))
        show(out, "multi gap", newMultiLineValueFromIndices(listOf(Index(0, 7), Index(14, 22)), d))
        show(out, "multi one", newMultiLineValueFromIndices(listOf(Index(23, 30)), d))
        show(out, "multi empty list", newMultiLineValueFromIndices(listOf(Index(3, 3), Index(9, 9)), d))
        show(out, "multi owned", newMultiLineValueFromString("a\n&lt;b", d))
        show(out, "multi zero", MultiLineValue())
        show(out, "builder one", ValueBuilder().addIndex(Index(0, 3)).build())
        show(out, "builder two", ValueBuilder().decoder(d).addIndex(Index(0, 3)).addSegment(Segment(14, 22)).build())
        show(out, "builder owned", ValueBuilder().ownedString("one\ntwo").build())
        show(out, "builder owned single", ValueBuilder().ownedBytes("one &amp; two".toByteArray()).decoder(d).build())
        show(out, "builder empty", ValueBuilder().build())
        show(out, "builder multi single", ValueBuilder().addIndex(Index(1, 4)).buildMultiLine())
        show(out, "builder single single", ValueBuilder().addIndex(Index(1, 4)).addIndex(Index(8, 9)).buildSingleLine())

        out.add("== lines")
        showLines(out, "owned", newLinesFromString("a\nb"))
        showLines(out, "zero", Lines())
        showLines(out, "one", newLinesFromSegments(listOf(Segment(0, 14))))
        showLines(out, "contiguous", newLinesFromSegments(listOf(Segment(0, 14), Segment(14, 22))))
        showLines(out, "gap", newLinesFromSegments(listOf(Segment(0, 14), Segment(16, 22))))
        showLines(out, "padding", newLinesFromSegments(listOf(Segment(0, 3, 2), Segment(14, 22))))
        showLines(
            out,
            "force",
            newLinesFromSegments(listOf(Segment(0, 3), Segment(23, 30, 0, true), Segment(30, 34, 0, true))),
        )
        showLines(out, "empty segs", newLinesFromSegments(emptyList()))
        val l = Lines()
        l.appendSegment(Segment(0, 3))
        l.appendSegment(Segment(14, 20))
        l.appendSegment(Segment(23, 25))
        l.truncate(2)
        showLines(out, "append truncate", l)

        out.add("== segments")
        val segs = listOf(
            Segment(14, 22),
            Segment(23, 30, 2),
            Segment(31, 34),
            Segment(5, 5),
            Segment(23, 30, 0, true),
            Segment(30, 30, 1),
        )
        for ((i, s) in segs.withIndex()) {
            out.add(
                "seg$i: ${f(s)} bytes=${esc(s.bytes(src).decodeToString())} str=${esc(s.str(src))} len=${s.len()} empty=${s.isEmpty()} " +
                    "blank=${s.isBlank(src)} trimR=${f(s.trimRightSpace(src))} trimL=${f(s.trimLeftSpace(src))} " +
                    "trimW1=${f(s.trimLeftSpaceWidth(1, src))} trimW3=${f(s.trimLeftSpaceWidth(3, src))} trimW0=${f(s.trimLeftSpaceWidth(0, src))} " +
                    "withStart=${f(s.withStart(s.start + 1))} withStop=${f(s.withStop(s.stop - 1))}",
            )
        }
        val bt = Segment(14, 22, 3).between(Segment(16, 22, 1))
        out.add("between ${bt.start},${bt.stop},${bt.padding}")
        assertEquals(VALUE_GOLDEN.trim(), out.joinToString("\n"))
    }
}

private val VALUE_GOLDEN = """
== values
single idx: value=foo & bar str=foo &amp; bar bytes=foo &amp; bar owned=false empty=false index=0-13 indices=[0-13] writeTo=foo & bar n=9 err=<nil>
single idx nodecoder: value=&amp; str=&amp; bytes=&amp; owned=false empty=false index=4-9 indices=[4-9] writeTo=&amp; n=5 err=<nil>
single owned: value=x & * y str=x &amp; \* y bytes=x &amp; \* y owned=true empty=false index=0-0 indices=[0-0] writeTo=x & * y n=7 err=<nil>
single owned empty: value= str= bytes= owned=true empty=true index=0-0 indices=[0-0] writeTo= n=0 err=<nil>
single zero: value= str= bytes= owned=true empty=true index=0-0 indices=[0-0] writeTo= n=0 err=<nil>
single seg: value=  baz*\n str=  baz\*\n bytes=  baz\*\n owned=false empty=false index=14-22 indices=[14-22] writeTo=  baz*\n n=7 err=<nil>
single empty idx: value= str= bytes= owned=false empty=true index=5-5 indices=[5-5] writeTo= n=0 err=<nil>
single withstop: value=foo &amp str=foo &amp bytes=foo &amp owned=false empty=false index=0-8 indices=[0-8] writeTo=foo &amp n=8 err=<nil>
multi idx: value=  baz*\n str=  baz\*\n bytes=  baz\*\n owned=false empty=false index=14-22 indices=[14-22] writeTo=  baz*\n n=7 err=<nil>
multi contiguous: value=foo & bar str=foo &amp; bar bytes=foo &amp; bar owned=false empty=false index=0-4 indices=[0-4 4-13] writeTo=foo & bar n=9 err=<nil>
multi gap: value=foo &am  baz*\n str=foo &am  baz\*\n bytes=foo &am  baz\*\n owned=false empty=false index=0-7 indices=[0-7 14-22] writeTo=foo &am  baz*\n n=14 err=<nil>
multi one: value=qux  \n  str=qux  \n  bytes=qux  \n  owned=false empty=false index=23-30 indices=[23-30] writeTo=qux  \n  n=7 err=<nil>
multi empty list: value= str= bytes= owned=false empty=true index=3-3 indices=[3-3 9-9] writeTo= n=0 err=<nil>
multi owned: value=a\n<b str=a\n&lt;b bytes=a\n&lt;b owned=true empty=false index=0-0 indices=[] writeTo=a\n<b n=4 err=<nil>
multi zero: value= str= bytes= owned=true empty=true index=0-0 indices=[] writeTo= n=0 err=<nil>
builder one: value=foo str=foo bytes=foo owned=false empty=false index=0-3 indices=[0-3] writeTo=foo n=3 err=<nil>
builder two: value=foo  baz*\n str=foo  baz\*\n bytes=foo  baz\*\n owned=false empty=false index=0-3 indices=[0-3 14-22] writeTo=foo  baz*\n n=10 err=<nil>
builder owned: value=one\ntwo str=one\ntwo bytes=one\ntwo owned=true empty=false index=0-0 indices=[] writeTo=one\ntwo n=7 err=<nil>
builder owned single: value=one & two str=one &amp; two bytes=one &amp; two owned=true empty=false index=0-0 indices=[0-0] writeTo=one & two n=9 err=<nil>
builder empty: value= str= bytes= owned=true empty=true index=0-0 indices=[0-0] writeTo= n=0 err=<nil>
builder multi single: value=oo  str=oo  bytes=oo  owned=false empty=false index=1-4 indices=[1-4] writeTo=oo  n=3 err=<nil>
builder single single: value= str= bytes= owned=true empty=true index=0-0 indices=[0-0] writeTo= n=0 err=<nil>
== lines
owned: bytes=a\nb str=a\nb owned=true writeTo=a\nb n=3 err=<nil>
zero: bytes= str= owned=true writeTo= n=0 err=<nil>
one: bytes=foo &amp; bar\n str=foo &amp; bar\n owned=false writeTo=foo &amp; bar\n n=14 err=<nil>
contiguous: bytes=foo &amp; bar\n  baz\*\n str=foo &amp; bar\n  baz\*\n owned=false writeTo=foo &amp; bar\n  baz\*\n n=22 err=<nil>
gap: bytes=foo &amp; bar\nbaz\*\n str=foo &amp; bar\nbaz\*\n owned=false writeTo=foo &amp; bar\nbaz\*\n n=20 err=<nil>
padding: bytes=  foo  baz\*\n str=  foo  baz\*\n owned=false writeTo=  foo  baz\*\n n=13 err=<nil>
force: bytes=fooqux  \n \n  \ne\n str=fooqux  \n \n  \ne\n owned=false writeTo=fooqux  \n \n  \ne\n n=16 err=<nil>
empty segs: bytes= str= owned=false writeTo= n=0 err=<nil>
append truncate: bytes=foo  baz\ str=foo  baz\ owned=false writeTo=foo  baz\ n=9 err=<nil>
== segments
seg0: 14,22,0,false bytes=  baz\*\n str=  baz\*\n len=8 empty=false blank=false trimR=14,21,0,false trimL=16,22,0,false trimW1=15,22,0,false trimW3=16,22,0,false trimW0=14,22,0,false withStart=15,22,0,false withStop=14,21,0,false
seg1: 23,30,2,false bytes=  qux  \n  str=  qux  \n  len=9 empty=false blank=false trimR=23,26,2,false trimL=23,30,0,false trimW1=23,30,1,false trimW3=23,30,0,false trimW0=23,30,2,false withStart=24,30,0,false withStop=23,29,2,false
seg2: 31,34,0,false bytes= \ne str= \ne len=3 empty=false blank=false trimR=31,34,0,false trimL=33,34,0,false trimW1=32,34,0,false trimW3=32,34,0,false trimW0=31,34,0,false withStart=32,34,0,false withStop=31,33,0,false
seg3: 5,5,0,false bytes= str= len=0 empty=true blank=true trimR=5,5,0,false trimL=5,5,0,false trimW1=5,5,0,false trimW3=5,5,0,false trimW0=5,5,0,false withStart=6,5,0,false withStop=5,4,0,false
seg4: 23,30,0,true bytes=qux  \n \n str=qux  \n \n len=7 empty=false blank=false trimR=23,26,0,false trimL=23,30,0,false trimW1=23,30,0,false trimW3=23,30,0,false trimW0=23,30,0,false withStart=24,30,0,false withStop=23,29,0,false
seg5: 30,30,1,false bytes=  str=  len=1 empty=false blank=true trimR=30,30,0,false trimL=30,30,0,false trimW1=30,30,0,false trimW3=30,30,0,false trimW0=30,30,1,false withStart=31,30,0,false withStop=30,29,1,false
between 14,16,2
"""
