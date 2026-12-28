// r8: add some parallelism (but back to non-optimized r1 version)
package gokt1brc

import go.bufio.newScanner
import go.fmt.fprint
import go.fmt.fprintf
import go.io.LimitedReader
import go.io.SeekStart
import go.io.Writer
import go.io.readFull
import go.os.open
import go.strconv.parseFloat

private data class R8Stats(val min: Double, val max: Double, val sum: Double, val count: Long)

fun r8(inputPath: String, output: Writer) {
    val parts = splitFile(inputPath, maxGoroutines)

    val resultsCh = Chan<Map<String, R8Stats>>()
    for (part in parts) {
        go { r8ProcessPart(inputPath, part.offset, part.size, resultsCh) }
    }

    val totals = mutableMapOf<String, R8Stats>()
    repeat(parts.size) {
        val result = resultsCh.receive()
        for ((station, s) in result) {
            val ts = totals[station]
            totals[station] = if (ts == null) {
                s
            } else {
                ts.copy(min = minOf(ts.min, s.min), max = maxOf(ts.max, s.max), sum = ts.sum + s.sum, count = ts.count + s.count)
            }
        }
    }

    val stations = totals.keys.sorted()

    fprint(output, "{")
    for ((i, station) in stations.withIndex()) {
        if (i > 0) fprint(output, ", ")
        val s = totals[station]!!
        val mean = s.sum / s.count.toDouble()
        fprintf(output, "%s=%.1f/%.1f/%.1f", station, s.min, mean, s.max)
    }
    fprint(output, "}\n")
}

private fun r8ProcessPart(inputPath: String, fileOffset: Long, fileSize: Long, resultsCh: Chan<Map<String, R8Stats>>) {
    val file = open(inputPath)
    defer { file.close() }
    file.seek(fileOffset, SeekStart)
    val f = LimitedReader().apply { r = file; n = fileSize }

    val stationStats = mutableMapOf<String, R8Stats>()

    val scanner = newScanner(f)
    while (scanner.scan()) {
        val line = scanner.text()
        val semi = line.indexOf(';')
        if (semi < 0) continue
        val station = line.substring(0, semi)
        val temp = parseFloat(line.substring(semi + 1), 64)

        val s = stationStats[station]
        stationStats[station] = if (s == null) {
            R8Stats(temp, temp, temp, 1)
        } else {
            s.copy(min = minOf(s.min, temp), max = maxOf(s.max, temp), sum = s.sum + temp, count = s.count + 1)
        }
    }

    resultsCh.send(stationStats)
}

data class Part(val offset: Long, val size: Long)

fun splitFile(inputPath: String, numParts: Int): List<Part> {
    val maxLineLength = 100L

    val f = open(inputPath)
    defer { f.close() }
    val size = f.stat().size()
    val splitSize = size / numParts

    val parts = ArrayList<Part>(numParts)
    var offset = 0L
    for (i in 0 until numParts) {
        if (i == numParts - 1) {
            if (offset < size) parts.add(Part(offset, size - offset))
            break
        }

        val seekOffset = maxOf(offset + splitSize - maxLineLength, 0L)
        f.seek(seekOffset, SeekStart)
        // Go reads up to 100 bytes and keeps the count on a short read; the throwing stub drops the count, so read only what is there.
        val buf = ByteArray(minOf(maxLineLength, size - seekOffset).toInt())
        val n = readFull(f, buf)
        val newline = lastNewline(buf, n)
        check(newline >= 0) { "newline not found at offset ${offset + splitSize - maxLineLength}" }
        val remaining = n - newline - 1
        val nextOffset = seekOffset + n - remaining
        parts.add(Part(offset, nextOffset - offset))
        offset = nextOffset
    }
    return parts
}
