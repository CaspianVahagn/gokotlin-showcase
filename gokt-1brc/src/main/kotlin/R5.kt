// r5: avoid searching for ';', parse the temperature from the end of the line
package gokt1brc

import go.bufio.newScanner
import go.fmt.fprint
import go.fmt.fprintf
import go.io.Writer
import go.os.open

private class R5Stats(var min: Int, var max: Int, var sum: Long, var count: Int)

fun r5(inputPath: String, output: Writer) {
    val f = open(inputPath)
    defer { f.close() }

    val stationStats = mutableMapOf<String, R5Stats>()

    val scanner = newScanner(f)
    while (scanner.scan()) {
        val line = scanner.bytes()

        val end = line.size
        val tenths = line[end - 1] - ZERO
        val ones = line[end - 3] - ZERO // line[end-2] is '.'
        val temp: Int
        val semicolon: Int
        if (line[end - 4] == SEMI) {
            temp = ones * 10 + tenths
            semicolon = end - 4
        } else if (line[end - 4] == MINUS) {
            temp = -(ones * 10 + tenths)
            semicolon = end - 5
        } else {
            val tens = line[end - 4] - ZERO
            if (line[end - 5] == SEMI) {
                temp = tens * 100 + ones * 10 + tenths
                semicolon = end - 5
            } else { // '-'
                temp = -(tens * 100 + ones * 10 + tenths)
                semicolon = end - 6
            }
        }

        val s = stationStats[line.toGoString(0, semicolon)]
        if (s == null) {
            stationStats[line.toGoString(0, semicolon)] = R5Stats(temp, temp, temp.toLong(), 1)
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
