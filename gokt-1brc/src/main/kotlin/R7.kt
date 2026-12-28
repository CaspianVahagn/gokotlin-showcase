// r7: use custom hash table and hash station name as we look for ';'
package gokt1brc

import go.bytes.compare
import go.bytes.equal
import go.fmt.fprint
import go.fmt.fprintf
import go.io.Writer
import go.os.open

private class R7Stats(var min: Int, var max: Int, var sum: Long, var count: Int)

private class R7Item(val key: ByteArray, val stat: R7Stats)

// FNV-1 64-bit constants from hash/fnv.
const val OFFSET64 = 14695981039346656037uL
const val PRIME64 = 1099511628211uL
const val NUM_BUCKETS = 1 shl 17 // number of hash buckets (power of 2)

fun r7(inputPath: String, output: Writer) {
    val f = open(inputPath)
    defer { f.close() }

    val items = arrayOfNulls<R7Item>(NUM_BUCKETS) // hash buckets, linearly probed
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
                    items[hashIndex] = R7Item(buf.copyOfRange(pos, semi), R7Stats(temp, temp, temp.toLong(), 1))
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

    val stationItems = items.filterNotNull().sortedWith { a, b -> compare(a.key, b.key) }

    fprint(output, "{")
    for ((i, item) in stationItems.withIndex()) {
        if (i > 0) fprint(output, ", ")
        val s = item.stat
        val mean = s.sum.toDouble() / s.count / 10
        fprintf(output, "%s=%.1f/%.1f/%.1f", item.key, s.min.toDouble() / 10, mean, s.max.toDouble() / 10)
    }
    fprint(output, "}\n")
}
