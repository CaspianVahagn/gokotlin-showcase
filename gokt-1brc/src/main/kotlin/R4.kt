// r4: use fixed point ints (*10) instead of doubles
package gokt1brc

import go.bufio.newScanner
import go.bytes.indexByte
import go.fmt.fprint
import go.fmt.fprintf
import go.io.Writer
import go.os.open

private class R4Stats(var min: Int, var max: Int, var sum: Long, var count: Int)

fun r4(inputPath: String, output: Writer) {
    val f = open(inputPath)
    defer { f.close() }

    val stationStats = mutableMapOf<String, R4Stats>()

    val scanner = newScanner(f)
    while (scanner.scan()) {
        val line = scanner.bytes()
        val semi = indexByte(line, SEMI.toUByte())
        if (semi < 0) continue

        var negative = false
        var index = semi + 1
        if (line[index] == MINUS) {
            index++
            negative = true
        }
        var temp = line[index] - ZERO
        index++
        if (line[index] != DOT) {
            temp = temp * 10 + (line[index] - ZERO)
            index++
        }
        index++ // skip '.'
        temp = temp * 10 + (line[index] - ZERO)
        if (negative) temp = -temp

        val s = stationStats[line.toGoString(0, semi)]
        if (s == null) {
            stationStats[line.toGoString(0, semi)] = R4Stats(temp, temp, temp.toLong(), 1)
        } else {
            s.min = minOf(s.min, temp)
            s.max = maxOf(s.max, temp)
            s.sum += temp
            s.count++
        }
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
