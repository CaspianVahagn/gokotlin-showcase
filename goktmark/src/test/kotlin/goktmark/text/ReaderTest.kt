package goktmark.text

import go.regexp.mustCompile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

// Port of text/reader_test.go.
class ReaderTest {
    @Test
    fun findSubMatchReader() {
        val s = "微笑"
        val r = newReader((":$s:").toByteArray(), newDecoder())
        val reg = mustCompile(":(\\p{L}+):")
        val match = r.findSubMatch(reg)
        assertNotNull(match)
        assertEquals(2, match.size)
        assertEquals(s, match[1].decodeToString())
    }
}
