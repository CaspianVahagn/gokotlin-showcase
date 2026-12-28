package goktmark.util

import go.unicode.han
import go.unicode.hangul
import go.unicode.hiragana
import go.unicode.`is` as unicodeIs
import go.unicode.katakana
import go.unicode.lm

// The blocks of Unicode that upstream declares as unicode.RangeTables; here they are the ranges themselves.

private fun isCJKSymbolsAndPunctuation(r: Int): Boolean = r in 0x3000..0x303F

/** IsEastAsianWideRune returns true if the given rune is an east asian wide character, otherwise false. */
fun isEastAsianWideRune(r: Char): Boolean =
    unicodeIs(hiragana, r) ||
        unicodeIs(katakana, r) ||
        unicodeIs(han, r) ||
        unicodeIs(lm, r) ||
        unicodeIs(hangul, r) ||
        isCJKSymbolsAndPunctuation(r.code)

/**
 * IsSpaceDiscardingUnicodeRune returns true if the given rune is space-discarding unicode character, otherwise false.
 * See https://www.w3.org/TR/2020/WD-css-text-3-20200429/#space-discard-set
 */
fun isSpaceDiscardingUnicodeRune(r: Char): Boolean {
    val c = r.code
    return c in 0x2E80..0x2EFF ||
        c in 0x2F00..0x2FDF ||
        c in 0x2FF0..0x2FFF ||
        c in 0x3000..0x303F ||
        c in 0x3040..0x309F ||
        c in 0x30A0..0x30FF ||
        c in 0x3130..0x318F ||
        c in 0x3190..0x319F ||
        c in 0x31C0..0x31EF ||
        c in 0x31F0..0x31FF ||
        c in 0x3300..0x33FF ||
        c in 0x3400..0x4DBF ||
        c in 0x4E00..0x9FFF ||
        c in 0xA000..0xA48F ||
        c in 0xA490..0xA4CF ||
        c in 0xF900..0xFAFF ||
        c in 0xFE10..0xFE1F ||
        c in 0xFE30..0xFE4F ||
        c in 0xFE50..0xFE6F ||
        c in 0xFF00..0xFFEF ||
        c in 0x1B000..0x1B0FF ||
        c in 0x1B100..0x1B12F ||
        c in 0x1B130..0x1B16F ||
        c in 0x20000..0x2A6DF ||
        c in 0x2A700..0x2B73F ||
        c in 0x2B740..0x2B81F ||
        c in 0x2B820..0x2CEAF ||
        c in 0x2CEB0..0x2EBEF ||
        c in 0x2F800..0x2FA1F ||
        c in 0x30000..0x3134F
}

/**
 * EastAsianWidth returns the east asian width of the given rune.
 * See https://www.unicode.org/reports/tr11/tr11-36.html
 */
fun eastAsianWidth(r: Char): String {
    val c = r.code
    return when {
        c == 0x3000 ||
        c in 0xFF01..0xFF60 ||
        c in 0xFFE0..0xFFE6 -> "F"

        c == 0x20A9 ||
        c in 0xFF61..0xFFBE ||
        c in 0xFFC2..0xFFC7 ||
        c in 0xFFCA..0xFFCF ||
        c in 0xFFD2..0xFFD7 ||
        c in 0xFFDA..0xFFDC ||
        c in 0xFFE8..0xFFEE -> "H"

        c in 0x1100..0x115F ||
        c in 0x11A3..0x11A7 ||
        c in 0x11FA..0x11FF ||
        c in 0x2329..0x232A ||
        c in 0x2E80..0x2E99 ||
        c in 0x2E9B..0x2EF3 ||
        c in 0x2F00..0x2FD5 ||
        c in 0x2FF0..0x2FFB ||
        c in 0x3001..0x303E ||
        c in 0x3041..0x3096 ||
        c in 0x3099..0x30FF ||
        c in 0x3105..0x312D ||
        c in 0x3131..0x318E ||
        c in 0x3190..0x31BA ||
        c in 0x31C0..0x31E3 ||
        c in 0x31F0..0x321E ||
        c in 0x3220..0x3247 ||
        c in 0x3250..0x32FE ||
        c in 0x3300..0x4DBF ||
        c in 0x4E00..0xA48C ||
        c in 0xA490..0xA4C6 ||
        c in 0xA960..0xA97C ||
        c in 0xAC00..0xD7A3 ||
        c in 0xD7B0..0xD7C6 ||
        c in 0xD7CB..0xD7FB ||
        c in 0xF900..0xFAFF ||
        c in 0xFE10..0xFE19 ||
        c in 0xFE30..0xFE52 ||
        c in 0xFE54..0xFE66 ||
        c in 0xFE68..0xFE6B ||
        c in 0x1B000..0x1B001 ||
        c in 0x1F200..0x1F202 ||
        c in 0x1F210..0x1F23A ||
        c in 0x1F240..0x1F248 ||
        c in 0x1F250..0x1F251 ||
        c in 0x20000..0x2F73F ||
        c in 0x2B740..0x2FFFD ||
        c in 0x30000..0x3FFFD -> "W"

        c in 0x0020..0x007E ||
        c in 0x00A2..0x00A3 ||
        c in 0x00A5..0x00A6 ||
        c == 0x00AC ||
        c == 0x00AF ||
        c in 0x27E6..0x27ED ||
        c in 0x2985..0x2986 -> "Na"

        c == 0x00A1 ||
        c == 0x00A4 ||
        c in 0x00A7..0x00A8 ||
        c == 0x00AA ||
        c in 0x00AD..0x00AE ||
        c in 0x00B0..0x00B4 ||
        c in 0x00B6..0x00BA ||
        c in 0x00BC..0x00BF ||
        c == 0x00C6 ||
        c == 0x00D0 ||
        c in 0x00D7..0x00D8 ||
        c in 0x00DE..0x00E1 ||
        c == 0x00E6 ||
        c in 0x00E8..0x00EA ||
        c in 0x00EC..0x00ED ||
        c == 0x00F0 ||
        c in 0x00F2..0x00F3 ||
        c in 0x00F7..0x00FA ||
        c == 0x00FC ||
        c == 0x00FE ||
        c == 0x0101 ||
        c == 0x0111 ||
        c == 0x0113 ||
        c == 0x011B ||
        c in 0x0126..0x0127 ||
        c == 0x012B ||
        c in 0x0131..0x0133 ||
        c == 0x0138 ||
        c in 0x013F..0x0142 ||
        c == 0x0144 ||
        c in 0x0148..0x014B ||
        c == 0x014D ||
        c in 0x0152..0x0153 ||
        c in 0x0166..0x0167 ||
        c == 0x016B ||
        c == 0x01CE ||
        c == 0x01D0 ||
        c == 0x01D2 ||
        c == 0x01D4 ||
        c == 0x01D6 ||
        c == 0x01D8 ||
        c == 0x01DA ||
        c == 0x01DC ||
        c == 0x0251 ||
        c == 0x0261 ||
        c == 0x02C4 ||
        c == 0x02C7 ||
        c in 0x02C9..0x02CB ||
        c == 0x02CD ||
        c == 0x02D0 ||
        c in 0x02D8..0x02DB ||
        c == 0x02DD ||
        c == 0x02DF ||
        c in 0x0300..0x036F ||
        c in 0x0391..0x03A1 ||
        c in 0x03A3..0x03A9 ||
        c in 0x03B1..0x03C1 ||
        c in 0x03C3..0x03C9 ||
        c == 0x0401 ||
        c in 0x0410..0x044F ||
        c == 0x0451 ||
        c == 0x2010 ||
        c in 0x2013..0x2016 ||
        c in 0x2018..0x2019 ||
        c in 0x201C..0x201D ||
        c in 0x2020..0x2022 ||
        c in 0x2024..0x2027 ||
        c == 0x2030 ||
        c in 0x2032..0x2033 ||
        c == 0x2035 ||
        c == 0x203B ||
        c == 0x203E ||
        c == 0x2074 ||
        c == 0x207F ||
        c in 0x2081..0x2084 ||
        c == 0x20AC ||
        c == 0x2103 ||
        c == 0x2105 ||
        c == 0x2109 ||
        c == 0x2113 ||
        c == 0x2116 ||
        c in 0x2121..0x2122 ||
        c == 0x2126 ||
        c == 0x212B ||
        c in 0x2153..0x2154 ||
        c in 0x215B..0x215E ||
        c in 0x2160..0x216B ||
        c in 0x2170..0x2179 ||
        c == 0x2189 ||
        c in 0x2190..0x2199 ||
        c in 0x21B8..0x21B9 ||
        c == 0x21D2 ||
        c == 0x21D4 ||
        c == 0x21E7 ||
        c == 0x2200 ||
        c in 0x2202..0x2203 ||
        c in 0x2207..0x2208 ||
        c == 0x220B ||
        c == 0x220F ||
        c == 0x2211 ||
        c == 0x2215 ||
        c == 0x221A ||
        c in 0x221D..0x2220 ||
        c == 0x2223 ||
        c == 0x2225 ||
        c in 0x2227..0x222C ||
        c == 0x222E ||
        c in 0x2234..0x2237 ||
        c in 0x223C..0x223D ||
        c == 0x2248 ||
        c == 0x224C ||
        c == 0x2252 ||
        c in 0x2260..0x2261 ||
        c in 0x2264..0x2267 ||
        c in 0x226A..0x226B ||
        c in 0x226E..0x226F ||
        c in 0x2282..0x2283 ||
        c in 0x2286..0x2287 ||
        c == 0x2295 ||
        c == 0x2299 ||
        c == 0x22A5 ||
        c == 0x22BF ||
        c == 0x2312 ||
        c in 0x2460..0x24E9 ||
        c in 0x24EB..0x254B ||
        c in 0x2550..0x2573 ||
        c in 0x2580..0x258F ||
        c in 0x2592..0x2595 ||
        c in 0x25A0..0x25A1 ||
        c in 0x25A3..0x25A9 ||
        c in 0x25B2..0x25B3 ||
        c in 0x25B6..0x25B7 ||
        c in 0x25BC..0x25BD ||
        c in 0x25C0..0x25C1 ||
        c in 0x25C6..0x25C8 ||
        c == 0x25CB ||
        c in 0x25CE..0x25D1 ||
        c in 0x25E2..0x25E5 ||
        c == 0x25EF ||
        c in 0x2605..0x2606 ||
        c == 0x2609 ||
        c in 0x260E..0x260F ||
        c in 0x2614..0x2615 ||
        c == 0x261C ||
        c == 0x261E ||
        c == 0x2640 ||
        c == 0x2642 ||
        c in 0x2660..0x2661 ||
        c in 0x2663..0x2665 ||
        c in 0x2667..0x266A ||
        c in 0x266C..0x266D ||
        c == 0x266F ||
        c in 0x269E..0x269F ||
        c in 0x26BE..0x26BF ||
        c in 0x26C4..0x26CD ||
        c in 0x26CF..0x26E1 ||
        c == 0x26E3 ||
        c in 0x26E8..0x26FF ||
        c == 0x273D ||
        c == 0x2757 ||
        c in 0x2776..0x277F ||
        c in 0x2B55..0x2B59 ||
        c in 0x3248..0x324F ||
        c in 0xE000..0xF8FF ||
        c in 0xFE00..0xFE0F ||
        c == 0xFFFD ||
        c in 0x1F100..0x1F10A ||
        c in 0x1F110..0x1F12D ||
        c in 0x1F130..0x1F169 ||
        c in 0x1F170..0x1F19A ||
        c in 0xE0100..0xE01EF ||
        c in 0xF0000..0xFFFFD ||
        c in 0x100000..0x10FFFD -> "A"

        else -> "N"
    }
}
