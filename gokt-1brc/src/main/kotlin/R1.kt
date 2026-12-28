// r1: simple, idiomatic Kotlin using bufio.Scanner and strconv.ParseFloat
package gokt1brc

import go.bufio.newScanner
import go.fmt.fprint
import go.fmt.fprintf
import go.io.Writer
import go.os.open
import go.strconv.parseFloat

private data class R1Stats(val min: Double, val max: Double, val sum: Double, val count: Long)

fun r1(inputPath: String, output: Writer) {
    val f = open(inputPath)
    defer { f.close() }

    val stationStats = mutableMapOf<String, R1Stats>()

    val scanner = newScanner(f)
    while (scanner.scan()) {
        val line = scanner.text()
        val semi = line.indexOf(';')
        if (semi < 0) continue
        val station = line.substring(0, semi)
        val temp = parseFloat(line.substring(semi + 1), 64)

        val s = stationStats[station]
        stationStats[station] = if (s == null) {
            R1Stats(temp, temp, temp, 1)
        } else {
            s.copy(min = minOf(s.min, temp), max = maxOf(s.max, temp), sum = s.sum + temp, count = s.count + 1)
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
