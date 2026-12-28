// r3: parse temperatures manually instead of using strconv.ParseFloat
package gokt1brc

import go.bufio.newScanner
import go.bytes.indexByte
import go.fmt.fprint
import go.fmt.fprintf
import go.io.Writer
import go.os.open

private class R3Stats(var min: Double, var max: Double, var sum: Double, var count: Long)

fun r3(inputPath: String, output: Writer) {
    val f = open(inputPath)
    defer { f.close() }

    val stationStats = mutableMapOf<String, R3Stats>()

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
        var temp = (line[index] - ZERO).toDouble()
        index++
        if (line[index] != DOT) {
            temp = temp * 10 + (line[index] - ZERO).toDouble()
            index++
        }
        index++ // skip '.'
        temp += (line[index] - ZERO).toDouble() / 10
        if (negative) temp = -temp

        val s = stationStats[line.toGoString(0, semi)]
        if (s == null) {
            stationStats[line.toGoString(0, semi)] = R3Stats(temp, temp, temp, 1)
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
        val mean = s.sum / s.count.toDouble()
        fprintf(output, "%s=%.1f/%.1f/%.1f", station, s.min, mean, s.max)
    }
    fprint(output, "}\n")
}
