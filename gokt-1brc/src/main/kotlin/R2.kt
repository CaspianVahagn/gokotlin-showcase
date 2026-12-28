// r2: use a mutable stats class as map value to avoid double hashing
package gokt1brc

import go.bufio.newScanner
import go.fmt.fprint
import go.fmt.fprintf
import go.io.Writer
import go.os.open
import go.strconv.parseFloat

private class R2Stats(var min: Double, var max: Double, var sum: Double, var count: Long)

fun r2(inputPath: String, output: Writer) {
    val f = open(inputPath)
    defer { f.close() }

    val stationStats = mutableMapOf<String, R2Stats>()

    val scanner = newScanner(f)
    while (scanner.scan()) {
        val line = scanner.text()
        val semi = line.indexOf(';')
        if (semi < 0) continue
        val station = line.substring(0, semi)
        val temp = parseFloat(line.substring(semi + 1), 64)

        val s = stationStats[station]
        if (s == null) {
            stationStats[station] = R2Stats(temp, temp, temp, 1)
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
