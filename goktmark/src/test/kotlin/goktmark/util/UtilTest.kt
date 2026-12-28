package goktmark.util

import go.bytes.Buffer
import go.strings.Builder
import go.unicode.utf8.encodeRune
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun bytes(s: String): ByteArray = s.toByteArray()

private fun str(b: ByteArray): String = b.decodeToString()

/** FNV-1a, 64 bit: the checksum that a Go program computed over the results of upstream's util package for the same inputs. */
private class Fnv {
    var hash = 0xcbf29ce484222325uL

    fun write(b: Int) {
        hash = (hash xor b.toULong()) * 0x100000001b3uL
    }

    fun write(bs: ByteArray) {
        for (b in bs) write(b.u)
    }

    fun write(s: String) = write(s.toByteArray())
}

private fun bit(b: Boolean): Int = if (b) 1 else 0

class UtilTest {
    // Go: util.IsSpace, IsPunct, UTF8Len for every byte, and whether URLEscape keeps an ASCII byte
    private val spaceGolden = "0000000001100100000000000000000010000000000000000000000000000000" + "0".repeat(192)
    private val punctGolden = "0000000000000000000000000000000001111111111111110000000000111111" +
        "1000000000000000000000000001111110000000000000000000000000011110" + "0".repeat(128)
    private val urlKeepGolden = "00000000000000000000000000000000010110011111111111111111111101011111111111111111111111111110000101111111111111111111111111100010"

    @Test
    fun byteTables() {
        val space = StringBuilder()
        val punct = StringBuilder()
        for (c in 0..255) {
            space.append(bit(isSpace(c.toByte())))
            punct.append(bit(isPunct(c.toByte())))
        }
        assertEquals(spaceGolden, space.toString())
        assertEquals(punctGolden, punct.toString())
        // utf8Len: 1 for ASCII, 99 for continuation bytes, C0, C1 and F8..FF, 2, 3, 4 for the leading bytes
        for (c in 0..255) {
            val want = when {
                c < 0x80 -> 1
                c < 0xc2 -> 99
                c < 0xe0 -> 2
                c < 0xf0 -> 3
                c < 0xf8 -> 4
                else -> 99
            }
            assertEquals(want, utf8Len(c.toByte()), "utf8Len($c)")
        }
    }

    @Test
    fun urlEscapeKeepsTheCharactersOfTheTable() {
        val keep = StringBuilder()
        for (c in 0..127) {
            val out = urlEscape(byteArrayOf(c.toByte()))
            keep.append(bit(out.size == 1 && out[0] == c.toByte()))
        }
        assertEquals(urlKeepGolden, keep.toString())
    }

    @Test
    fun characterClasses() {
        assertTrue(isNumeric('7'.b))
        assertFalse(isNumeric('a'.b))
        assertTrue(isHexDecimal('F'.b))
        assertTrue(isHexDecimal('0'.b))
        assertFalse(isHexDecimal('g'.b))
        assertTrue(isAlphaNumeric('z'.b))
        assertFalse(isAlphaNumeric('_'.b))
        assertTrue(isPunctRune('。'))
        assertTrue(isPunctRune('+'))
        assertTrue(isSpaceRune(' '))
        assertFalse(isSpaceRune('a'))
    }

    @Test
    fun escapeHTMLEscapesAndSharesTheInputOtherwise() {
        val plain = bytes("plain text")
        assertTrue(plain === escapeHTML(plain))
        assertEquals("a &lt;b&gt; &amp; &quot;c&quot;", str(escapeHTML(bytes("a <b> & \"c\""))))
        assertEquals("�x", str(escapeHTML(byteArrayOf(0, 'x'.b))))
        assertContentEquals(bytes("&amp;"), escapeHTMLByte('&'.b)!!)
        assertNull(escapeHTMLByte('a'.b))
    }

    @Test
    fun urlEscapeCases() {
        assertEquals("http://a.b/c%20d", str(urlEscape(bytes("http://a.b/c d"))))
        assertEquals("a%2Fb", str(urlEscape(bytes("a%2Fb"))))
        assertEquals("a%25b", str(urlEscape(bytes("a%b"))))
        assertEquals("%E3%81%82", str(urlEscape(bytes("あ"))))
        assertEquals("a&amp;b", str(urlEscape(bytes("a&b"))))
        assertEquals("it's", str(urlEscape(bytes("it's"))))
        val plain = bytes("https://example.com/a?b=c#d")
        assertTrue(plain === urlEscape(plain))
    }

    @Test
    fun trimming() {
        assertEquals("a b", str(trimLeftSpace(trimRightSpace(bytes(" \t a b\n\n")))))
        assertEquals(3, trimLeftSpaceLength(bytes(" \t a")))
        assertEquals(2, trimRightSpaceLength(bytes("a \n")))
        assertEquals(3, trimRightSpaceLength(bytes("   ")))
        assertEquals(0, trimLeftSpaceLength(bytes("")))
        assertEquals("a..", str(trimLeft(bytes("--a.."), bytes("-"))))
        assertEquals("..a", str(trimRight(bytes("..a=="), bytes("="))))
        assertEquals(2, trimLeftLength(bytes("--a"), bytes("-")))
        assertEquals(3, trimRightLength(bytes("a==="), bytes("=")))
        assertEquals("", str(trimLeft(bytes("---"), bytes("-"))))
        assertEquals("", str(trimRight(bytes("---"), bytes("-"))))
        assertTrue(isBlank(bytes(" \t\n")))
        assertFalse(isBlank(bytes(" x")))
    }

    @Test
    fun indentation() {
        assertEquals(1 to 2, indentPosition(bytes("\taaaa"), 0, 2))
        assertEquals(-1 to -1, indentPosition(bytes("  a"), 0, 3))
        assertEquals(0 to 0, indentPosition(bytes("a"), 0, 0))
        assertEquals(2 to 0, indentPositionPadding(bytes("  a"), 0, 0, 2))
        assertEquals(1 to 0, indentPositionPadding(bytes("  a"), 0, 1, 2))
        assertEquals(6 to 4, indentWidth(bytes(" \t  a"), 0))
        assertEquals(4 to 3, indentWidthN(bytes("  \t\t  x"), 0, 4))
        assertEquals(2, firstNonSpacePosition(bytes("\t a")))
        assertEquals(-1, firstNonSpacePosition(bytes("  \n")))
        assertEquals(-1, firstNonSpacePosition(bytes("   ")))
        assertEquals(4, tabWidth(0))
        assertEquals(1, tabWidth(3))
    }

    @Test
    fun linkReferences() {
        assertEquals("foo bar", toLinkReference(bytes("  Foo \t BAR ")))
        assertEquals("ss", toLinkReference(bytes("ß")))
        assertEquals("ss", toLinkReference(bytes("ẞ")))
        assertEquals("a b", toLinkReference(bytes("A\n\nB")))
    }

    @Test
    fun replaceSpacesAndVisualize() {
        assertEquals("a-b-c", str(replaceSpaces(bytes("a  b \t\n c"), '-'.b)))
        assertEquals("a-b-", str(replaceSpaces(bytes("a b "), '-'.b)))
        val plain = bytes("ab")
        assertTrue(plain === replaceSpaces(plain, '-'.b))
        assertEquals("a[SPACE]b[TAB][NEWLINE]\n[CR][NUL][U+FFFD]", str(visualizeSpaces(bytes("a b\t\n\r\u0000�"))))
    }

    @Test
    fun toRuneAndValidRune() {
        assertEquals('あ', toRune(bytes("xあy"), 3))
        assertEquals('x', toRune(bytes("xあy"), 0))
        assertEquals('�', toValidRune(0.toChar()))
        assertEquals('a', toValidRune('a'))
        assertEquals('�', toValidRune(0xD800.toChar()))
    }

    @Test
    fun copyOnWriteBuffer() {
        val src = bytes("hello")
        val untouched = CopyOnWriteBuffer(src)
        assertFalse(untouched.isCopied())
        assertTrue(src === untouched.bytes())

        val written = CopyOnWriteBuffer(src)
        written.write(bytes("ab"))
        written.writeByte('c'.b)
        written.writeString("d")
        assertTrue(written.isCopied())
        assertEquals("abcd", str(written.bytes()))
        assertEquals("hello", str(src))

        val appended = CopyOnWriteBuffer(src)
        appended.append(bytes("!"))
        appended.appendByte('?'.b)
        appended.appendString("..")
        assertEquals("hello!?..", str(appended.bytes()))

        val ranged = CopyOnWriteBuffer(src)
        ranged.writeRange(src, 1, 3)
        assertEquals("el", str(ranged.bytes()))
    }

    @Test
    fun bytesFilter() {
        val f = newBytesFilterString("script,pre,style,textarea,a")
        assertTrue(f.containsString("script"))
        assertTrue(f.containsString("a"))
        assertFalse(f.containsString("scrip"))
        assertFalse(f.containsString("scripts"))
        assertFalse(f.containsString("b"))
        assertFalse(f.containsString(""))
        val g = f.extendString("b,div")
        assertTrue(g.containsString("div"))
        assertTrue(g.containsString("script"))
        assertFalse(f.containsString("div"))
        val h = g.extend(bytes("span"))
        assertTrue(h.contains(bytes("span")))
        assertFalse(g.contains(bytes("span")))
        val e = newBytesFilter(bytes("x"), bytes("yy"))
        e.addString("zzz")
        assertTrue(e.contains(bytes("yy")))
        assertTrue(e.containsString("zzz"))
        assertFalse(e.containsString("zz"))
    }

    @Test
    fun prioritizedValues() {
        val l: PrioritizedValues<String> = ArrayList()
        l.add(prioritized("c", 300))
        l.add(prioritized("a", 100))
        l.add(prioritized("b", 200))
        l.sortByPriority()
        assertEquals(listOf("a", "b", "c"), l.map { it.value })
        l.removeValue("b")
        assertEquals(listOf("a", "c"), l.map { it.value })
        l.removeValue("zzz")
        assertEquals(2, l.size)
    }

    @Test
    fun bufWriters() {
        val buf = Buffer()
        val w = newBufWriter(buf)
        w.writeString("a")
        w.writeByte('b'.b)
        w.writeRune('あ')
        w.write(bytes("d"))
        w.flush()
        assertEquals("abあd", buf.toString())
        assertTrue(newBufWriter(w) === w)

        val sb = Builder()
        val w2 = newBufWriterSize(sb, 16)
        w2.writeString("xy")
        w2.writeByte('z'.b)
        w2.flush()
        assertEquals("xyz", sb.toString())
    }

    @Test
    fun html5Entities() {
        val e = lookUpHTML5EntityByName("amp")
        assertEquals("&", str(e!!.characters))
        assertEquals("amp", e.name)
        assertEquals("≂̸", str(lookUpHTML5EntityByName("NotEqualTilde")!!.characters))
        assertNull(lookUpHTML5EntityByName("notanentity"))
        assertNull(lookUpHTML5EntityByName("amp;"))
    }

    @Test
    fun caseFoldingKeepsASCIIOnlyInputsAndFoldsTheRest() {
        val plain = bytes("already lower")
        assertTrue(plain === doFullUnicodeCaseFolding(plain))
        assertEquals("abc ss ὀδυσσεύσ", str(doFullUnicodeCaseFolding(bytes("ABC ß ὈΔΥΣΣΕΎΣ"))))
        assertEquals("�x", str(doFullUnicodeCaseFolding(bytes("�X"))))
    }

    // --- differential tests: checksums of results that upstream's util package gave for the same inputs ---

    @Test
    fun runeClassesAgreeWithUpstreamForEveryRune() {
        val eaw = Fnv()
        val wide = Fnv()
        val discard = Fnv()
        val punct = Fnv()
        val space = Fnv()
        for (r in 0..0x10FFFF) {
            val c = r.toChar()
            eaw.write(eastAsianWidth(c) + ",")
            wide.write(bit(isEastAsianWideRune(c)))
            discard.write(bit(isSpaceDiscardingUnicodeRune(c)))
            punct.write(bit(isPunctRune(c)))
            space.write(bit(isSpaceRune(c)))
        }
        assertEquals(0x1ed12dc2049652c7uL, eaw.hash, "EastAsianWidth")
        assertEquals(0x00248bc0218d5a6buL, wide.hash, "IsEastAsianWideRune")
        assertEquals(0xb2981900005315c5uL, discard.hash, "IsSpaceDiscardingUnicodeRune")
        assertEquals(0xd7df4aa476dd3d92uL, punct.hash, "IsPunctRune")
        assertEquals(0x05d570bb8c3ec7acuL, space.hash, "IsSpaceRune")
    }

    @Test
    fun caseFoldingAgreesWithUpstreamForEveryRune() {
        val h = Fnv()
        val buf = ByteArray(8)
        for (r in 0..0x10FFFF) {
            if (r in 0xD800..0xDFFF) continue
            val n = encodeRune(buf, r.toChar())
            h.write(doFullUnicodeCaseFolding(buf.copyOfRange(0, n)))
            h.write(0)
        }
        assertEquals(0x59f7f69a7b6d94dcuL, h.hash)
    }

    @Test
    fun escapesAgreeWithUpstream() {
        val url = Fnv()
        val html = Fnv()
        for (c in 0..255) {
            for (d in 0..255) {
                val s = byteArrayOf(c.toByte(), d.toByte())
                url.write(urlEscape(s))
                url.write(0)
                html.write(escapeHTML(s))
                html.write(0)
            }
            url.write(urlEscape(byteArrayOf(c.toByte(), 'a'.b, '%'.b, '4'.b, '1'.b, c.toByte())))
            url.write(0)
            url.write(urlEscape(byteArrayOf(0xe3.toByte(), 0x81.toByte(), c.toByte(), 0xe3.toByte(), 0x81.toByte(), 0x82.toByte())))
            url.write(0)
        }
        assertEquals(0xf33fc37603d4a2b2uL, url.hash, "URLEscape")
        assertEquals(0xac1de9b1a18040fduL, html.hash, "EscapeHTML")
    }

    @Test
    fun html5EntitiesAgreeWithUpstream() {
        val h = Fnv()
        var i = 0
        while (i < html5EntityData.size) {
            val e = lookUpHTML5EntityByName(html5EntityData[i])!!
            h.write(e.name)
            h.write(0)
            h.write(e.characters)
            h.write(0)
            i += 2
        }
        assertEquals(2124, html5EntityData.size / 2)
        assertEquals(0xe8150587f1fbc054uL, h.hash)
    }
}
