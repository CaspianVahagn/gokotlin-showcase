// r6: don't use bufio.Scanner to avoid scanning some bytes twice
package gokt1brc

import go.fmt.fprint
import go.fmt.fprintf
import go.io.Reader
import go.io.Writer
import go.bytes.indexByte
import go.errors.`is`
import go.io.eof
import go.os.open

private class R6Stats(var min: Int, var max: Int, var sum: Long, var count: Int)

const val READ_SIZE = 1024 * 1024

/** Reads the next block of [r] behind the [keep] bytes at the start of [buf]; returns the number of bytes now in [buf] (`keep` at the end of the input). */
fun refill(r: Reader, buf: ByteArray, keep: Int): Int {
    val n = try {
        r.read(buf.view(keep))
    } catch (e: GoError) {
        if (`is`(e, eof)) 0 else throw e
    }
    return keep + n
}

/** The index of the last '\n' in `buf[0 until end]`, or -1. */
fun lastNewline(buf: ByteArray, end: Int): Int {
    var i = end - 1
    while (i >= 0 && buf[i] != NEWLINE) i--
    return i
}

fun r6(inputPath: String, output: Writer) {
    val f = open(inputPath)
    defer { f.close() }

    val stationStats = mutableMapOf<String, R6Stats>()

    val buf = ByteArray(READ_SIZE)
    var readStart = 0
    while (true) {
        val end = refill(f, buf, readStart)
        if (end == 0) break
        val newline = lastNewline(buf, end)
        if (newline < 0) break

        var pos = 0
        while (pos <= newline) {
            val nameLength = indexByte(buf.view(pos, newline + 1), SEMI.toUByte())
            if (nameLength < 0) break // only lines without a ';' are left
            val semi = pos + nameLength

            var index = semi + 1
            var negative = false
            if (buf[index] == MINUS) {
                negative = true
                index++
            }
            var temp = buf[index] - ZERO
            index++
            if (buf[index] != DOT) {
                temp = temp * 10 + (buf[index] - ZERO)
                index++
            }
            index++ // skip '.'
            temp = temp * 10 + (buf[index] - ZERO)
            index += 2 // skip last digit and '\n'
            if (negative) temp = -temp

            val s = stationStats[buf.toGoString(pos, semi)]
            if (s == null) {
                stationStats[buf.toGoString(pos, semi)] = R6Stats(temp, temp, temp.toLong(), 1)
            } else {
                s.min = minOf(s.min, temp)
                s.max = maxOf(s.max, temp)
                s.sum += temp
                s.count++
            }
            pos = index
        }

        buf.copyInto(buf, 0, newline + 1, end)
        readStart = end - newline - 1
    }

    val stations = stationStats.keys.sorted()

    fprint(output, "{")
    for ((i, station) in stations.withIndex()) {
        if (i > 0) fprint(output, ", ")
        val s = stationStats[station]!!
        val mean = s.sum.toDouble() / s.count / 10
        fprintf(output, "%s=%.1f/%.1f/%.1f", station, s.min.toDouble() / 10, mean, s.max.toDouble() / 10)
    }
    fprint(output, "}\n")
}
