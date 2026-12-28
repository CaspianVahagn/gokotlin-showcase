package goktmark.text

import go.bytes.Buffer
import go.testing.T
import gokotlin.testing.subtest
import kotlin.test.Test
import kotlin.test.assertEquals

// Port of text/decoder_test.go.
class DecoderTest {
    @Test
    fun decoder() {
        val s = "foo\\:\\) &amp;ab&#x3A; &#58;"
        val d = newDecoder()
        assertEquals("foo:) &ab: :", d.decode(s.toByteArray()).decodeToString())
    }

    private class Case(val name: String, val input: String, val want: String)

    /**
     * TestDecoderCursorInvalidation exercises Decode/DecodeTo's jump-based '&'/'\' cursor tracking, where consuming one
     * match can invalidate (and require recomputing) the cached position of the other, or leave it untouched.
     */
    @Test
    fun decoderCursorInvalidation(t: T) {
        val cases = listOf(
            Case("backslash escapes ampersand, entity not reprocessed", """\&amp;""", "&amp;"),
            Case("failed entity immediately followed by real entity", "&&amp;", "&&"),
            Case("backslash-escaped backslash leaves following entity intact", """\\&amp;""", """\&"""),
            Case("trailing lone backslash", """abc\""", """abc\"""),
            Case("trailing bare ampersand", "abc&", "abc&"),
            Case("hex entity followed immediately by escape", """&#x26;\*""", "&*"),
            Case("consecutive entities", "&amp;&amp;&amp;", "&&&"),
            Case("ampersand immediately followed by backslash escape", """&*\*""", "&**"),
            Case("decimal entity then bare ampersand", "&#38;&", "&&"),
            Case("named entity with no trailing semicolon", "&amp", "&amp"),
        )
        val d = newDecoder()
        for (c in cases) {
            t.subtest(c.name) { st ->
                val got = d.decode(c.input.toByteArray()).decodeToString()
                assertEquals(c.want, got, "Decode(" + c.input + ")")
                val buf = Buffer()
                d.decodeTo(buf, c.input.toByteArray())
                assertEquals(c.want, buf.toString(), "DecodeTo(" + c.input + ")")
            }
        }
    }

    @Test
    fun decoderEscapedSpace() {
        val d = newDecoder(withEscapedSpace())
        val input = "a\\ b\\&c"
        val want = "ab&c"
        assertEquals(want, d.decode(input.toByteArray()).decodeToString())
        val buf = Buffer()
        d.decodeTo(buf, input.toByteArray())
        assertEquals(want, buf.toString())
    }

    @Test
    fun escapedSpaceIsKeptWithoutTheOption() {
        val d = newDecoder()
        assertEquals("a\\ b", d.decode("a\\ b".toByteArray()).decodeToString())
    }

    @Test
    fun numericReferencesOutsideUnicodeAreReplacementCharacters() {
        val d = newDecoder()
        assertEquals("�", d.decode("&#0;".toByteArray()).decodeToString())
        assertEquals("�", d.decode("&#x110000;".toByteArray()).decodeToString())
        assertEquals("�", d.decode("&#xD800;".toByteArray()).decodeToString())
        assertEquals("&#12345678;", d.decode("&#12345678;".toByteArray()).decodeToString())
        assertEquals("😀", d.decode("&#x1F600;".toByteArray()).decodeToString())
    }

    @Test
    fun namedEntitiesWithTwoCodePoints() {
        val d = newDecoder()
        assertEquals("≂̸", d.decode("&NotEqualTilde;".toByteArray()).decodeToString())
        assertEquals("Æ", d.decode("&AElig;".toByteArray()).decodeToString())
    }
}
