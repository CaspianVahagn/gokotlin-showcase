// r9: all the previous optimizations plus parallel execution
package gokt1brc

import go.bytes.equal
import go.fmt.fprint
import go.fmt.fprintf
import go.io.LimitedReader
import go.io.SeekStart
import go.io.Writer
import go.os.open

class R9Stats(var min: Int, var max: Int, var sum: Long, var count: Int)

private class R9Item(val key: ByteArray, val stat: R9Stats)

fun r9(inputPath: String, output: Writer) {
    val parts = splitFile(inputPath, maxGoroutines)

    val resultsCh = Chan<Map<String, R9Stats>>()
    for (part in parts) {
        go { r9ProcessPart(inputPath, part.offset, part.size, resultsCh) }
    }

    val totals = mutableMapOf<String, R9Stats>()
    repeat(parts.size) {
        val result = resultsCh.receive()
        for ((station, s) in result) {
            val ts = totals[station]
            if (ts == null) {
                totals[station] = s
                continue
            }
            ts.min = minOf(ts.min, s.min)
            ts.max = maxOf(ts.max, s.max)
            ts.sum += s.sum
            ts.count += s.count
        }
    }

    val stations = totals.keys.sorted()

    fprint(output, "{")
    for ((i, station) in stations.withIndex()) {
        if (i > 0) fprint(output, ", ")
        val s = totals[station]!!
        val mean = s.sum.toDouble() / s.count / 10
        fprintf(output, "%s=%.1f/%.1f/%.1f", station, s.min.toDouble() / 10, mean, s.max.toDouble() / 10)
    }
    fprint(output, "}\n")
}

private fun r9ProcessPart(inputPath: String, fileOffset: Long, fileSize: Long, resultsCh: Chan<Map<String, R9Stats>>) {
    val file = open(inputPath)
    defer { file.close() }
    file.seek(fileOffset, SeekStart)
    val f = LimitedReader().apply { r = file; n = fileSize }

    val items = arrayOfNulls<R9Item>(NUM_BUCKETS) // hash buckets, linearly probed
    var size = 0 // number of active items in items

    val buf = ByteArray(READ_SIZE)
    var readStart = 0
    while (true) {
        val end = refill(f, buf, readStart)
        if (end == 0) break
        val newline = lastNewline(buf, end)
        if (newline < 0) break

        var pos = 0
        while (pos <= newline) {
            var hash = OFFSET64
            var semi = pos
            while (semi <= newline) {
                val c = buf[semi]
                if (c == SEMI) break
                hash = (hash xor c.toUByte().toULong()) * PRIME64 // FNV-1a is XOR then *
                semi++
            }
            if (semi > newline) break // only lines without a ';' are left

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

            var hashIndex = (hash and (NUM_BUCKETS - 1).toULong()).toInt()
            while (true) {
                val item = items[hashIndex]
                if (item == null) {
                    // Found empty slot, add new item (copying key).
                    items[hashIndex] = R9Item(buf.copyOfRange(pos, semi), R9Stats(temp, temp, temp.toLong(), 1))
                    size++
                    check(size <= NUM_BUCKETS / 2) { "too many items in hash table" }
                    break
                }
                if (equal(item.key, buf.view(pos, semi))) {
                    // Found matching slot, add to existing stats.
                    val s = item.stat
                    s.min = minOf(s.min, temp)
                    s.max = maxOf(s.max, temp)
                    s.sum += temp
                    s.count++
                    break
                }
                // Slot already holds another key, try next slot (linear probe).
                hashIndex++
                if (hashIndex >= NUM_BUCKETS) hashIndex = 0
            }
            pos = index
        }

        buf.copyInto(buf, 0, newline + 1, end)
        readStart = end - newline - 1
    }

    val result = mutableMapOf<String, R9Stats>()
    for (item in items) {
        if (item == null) continue
        result[item.key.toGoString()] = item.stat
    }
    resultsCh.send(result)
}
