package goktmark.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// goktmark's own: SegmentList (a value array) holds what upstream holds as a []Segment; it has to give back every Segment as it was added.
class SegmentListTest {
    private fun seg(start: Int, stop: Int, padding: Int, forceNewline: Boolean): Segment = Segment(start, stop, padding, forceNewline)

    private fun same(want: Segment, got: Segment) {
        assertEquals(want.start, got.start)
        assertEquals(want.stop, got.stop)
        assertEquals(want.padding, got.padding)
        assertEquals(want.forceNewline, got.forceNewline)
    }

    @Test
    fun keepsEverySegmentPastGrowth() {
        // past the first array (8 segments) and its first growth; negative padding as Segment.between can give
        val want = (0 until 40).map { seg(it * 10, it * 10 + 7, it % 5 - 2, it % 3 == 0) }
        val l = SegmentList()
        for (s in want) {
            l.add(s)
        }
        assertEquals(want.size, l.size)
        for (i in want.indices) {
            same(want[i], l[i])
            assertEquals(want[i].padding, l.padding(i))
            assertEquals(want[i].forceNewline, l.forceNewline(i))
        }
        val back = l.toList()
        for (i in want.indices) {
            same(want[i], back[i])
        }
    }

    @Test
    fun setAndTruncate() {
        val l = segmentListOf(listOf(seg(0, 3, 0, false), seg(4, 9, 1, true), seg(10, 12, 0, false)))
        l[0] = seg(1, 2, -1, true)
        l[2] = seg(11, 12, 3, false)
        same(seg(1, 2, -1, true), l[0])
        same(seg(4, 9, 1, true), l[1])
        same(seg(11, 12, 3, false), l[2])
        l.truncate(1)
        assertEquals(1, l.size)
        l.add(seg(20, 25, 0, true))
        same(seg(20, 25, 0, true), l[1])
    }

    @Test
    fun bytesBlankAndTrim() {
        val source = "  ab  \n   \n".toByteArray()
        val l = SegmentList()
        l.add(seg(0, 7, 2, false))
        l.add(seg(7, 11, 0, false))
        assertEquals(seg(0, 7, 2, false).bytes(source).decodeToString(), l.bytes(0, source).decodeToString())
        assertFalse(l.isBlank(0, source))
        assertTrue(l.isBlank(1, source))
        l.trimRightSpace(0, source)
        same(seg(0, 7, 2, false).trimRightSpace(source), l[0])
    }
}
