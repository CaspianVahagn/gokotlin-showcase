package goktmark.parser

import goktmark.util.b
import goktmark.util.isAlphaNumeric
import goktmark.util.u

/** Bit 1: a byte allowed after the scheme, bit 2: an ASCII letter, bit 4: a byte of the scheme (upstream's urlTable, built from its rules). */
private val urlTable: IntArray = IntArray(256).also {
    for (c in 0x21..0xff) {
        it[c] = 1
    }
    it['<'.code] = 0
    it['>'.code] = 0
    for (c in '0'..'9') {
        it[c.code] = 5
    }
    it['+'.code] = 5
    it['-'.code] = 5
    it['.'.code] = 5
    for (c in 'A'..'Z') {
        it[c.code] = 7
    }
    for (c in 'a'..'z') {
        it[c.code] = 7
    }
}

/** The bytes of the local part of an email address (upstream's emailTable). */
private val emailTable: BooleanArray = BooleanArray(256).also {
    for (c in "!#\$%&'*+-/=?^_`{|}~.") {
        it[c.code] = true
    }
    for (c in '0'..'9') {
        it[c.code] = true
    }
    for (c in 'A'..'Z') {
        it[c.code] = true
    }
    for (c in 'a'..'z') {
        it[c.code] = true
    }
}

/**
 * ScanURL returns a stop index value if the given bytes seem an URL.
 * This function is equivalent to [A-Za-z][A-Za-z0-9.+-]{1,31}:[^<>\x00-\x20]* .
 */
fun scanURL(b: ByteArray): Int {
    var i = 0
    if (b.size == 0 || urlTable[b[i].u] and 7 != 7) return -1
    i++
    while (i < b.size) {
        if (urlTable[b[i].u] and 4 != 4) break
        i++
    }
    if (i == 1 || i > 32 || i >= b.size) return -1
    if (b[i] != ':'.b) return -1
    i++
    while (i < b.size) {
        if (urlTable[b[i].u] and 1 != 1) break
        i++
    }
    return i
}

/** ScanEmail returns a stop index value if the given bytes seem an email address. */
fun scanEmail(b: ByteArray): Int {
    var i = 0
    val lim = minOf(b.size, 64)
    while (i < lim) {
        if (!emailTable[b[i].u]) break
        i++
    }
    if (i == 0) return -1
    if (i >= b.size || b[i] != '@'.b) return -1
    i++
    if (i >= b.size) return -1
    val n = scanDomain(b.view(i))
    if (n == 0) return -1
    return i + n
}

/** ScanDomain returns a stop index value if the given bytes seem a domain name. */
fun scanDomain(b: ByteArray): Int {
    var n = scanDomainLabel(b, 0)
    if (n == 0) return 0
    while (n < b.size && b[n] == '.'.b) {
        val m = scanDomainLabel(b, n + 1)
        if (m == 0) break
        n += 1 + m
        if (n > 255) return 0
    }
    return n
}

/** scanDomainLabel(b[from:]) without the slice. */
private fun scanDomainLabel(b: ByteArray, from: Int): Int {
    val len = b.size - from
    if (len <= 0 || !isAlphaNumeric(b[from])) return 0
    val limit = minOf(len, 63) // 1 + 61 + 1
    var i = 1
    while (i < limit && (isAlphaNumeric(b[from + i]) || b[from + i] == '-'.b)) {
        i++
    }
    while (i > 1 && b[from + i - 1] == '-'.b) {
        i--
    }
    return i
}
