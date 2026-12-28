// r10: all the previous optimizations plus faster semicolon finding and hashing (SWAR: 8 bytes per step)
//
// Ported from the Go r10, with ideas from this fast Java solution:
// https://github.com/gunnarmorling/1brc/blob/main/src/main/java/dev/morling/onebrc/CalculateAverage_mtopolnik.java
package gokt1brc

import go.bytes.equal
import go.fmt.fprint
import go.fmt.fprintf
import go.io.LimitedReader
import go.io.SeekStart
import go.io.Writer
import go.math.bits.rotateLeft64
import go.math.bits.trailingZeros64
import go.os.open

const val BROADCAST_SEMICOLON = 0x3B3B3B3B3B3B3B3BuL
const val BROADCAST_0X01 = 0x0101010101010101uL
const val BROADCAST_0X80 = 0x8080808080808080uL

class R10Stats(var min: Int, var max: Int, var sum: Long, var count: Int)

private class R10Item(val key: ByteArray, val stat: R10Stats)

fun r10(inputPath: String, output: Writer) {
    val parts = splitFile(inputPath, maxGoroutines)

    val resultsCh = Chan<Map<String, R10Stats>>()
    for (part in parts) {
        go { r10ProcessPart(inputPath, part.offset, part.size, resultsCh) }
    }

    val totals = mutableMapOf<String, R10Stats>()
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

private fun r10ProcessPart(inputPath: String, fileOffset: Long, fileSize: Long, resultsCh: Chan<Map<String, R10Stats>>) {
    val file = open(inputPath)
    defer { file.close() }
    file.seek(fileOffset, SeekStart)
    val f = LimitedReader().apply { r = file; n = fileSize }

    val items = arrayOfNulls<R10Item>(NUM_BUCKETS) // hash buckets, linearly probed
    var size = 0 // number of active items in items

    val buf = ByteArray(READ_SIZE)
    var readStart = 0
    while (true) {
        val end = refill(f, buf, readStart)
        if (end == 0) break
        val newline = lastNewline(buf, end)
        if (newline < 0) break
        val chunkEnd = newline + 1

        var pos = 0
        chunkLoop@ while (true) {
            if (chunkEnd - pos < 8) break@chunkLoop

            val hash: ULong
            var nameLen: Int
            var nameWord0 = wordAt(buf, pos)
            var matchBits = semicolonMatchBits(nameWord0)
            if (matchBits != 0uL) {
                // semicolon is in the first 8 bytes
                nameLen = calcNameLen(matchBits)
                nameWord0 = maskWord(nameWord0, matchBits)
                hash = calcHash(nameWord0)
            } else {
                // station name is longer so keep looking for the semicolon in 8-byte words
                nameLen = 8
                hash = calcHash(nameWord0)
                while (true) {
                    if (nameLen > chunkEnd - pos - 8) break@chunkLoop
                    matchBits = semicolonMatchBits(wordAt(buf, pos + nameLen))
                    if (matchBits != 0uL) {
                        nameLen += calcNameLen(matchBits)
                        break
                    }
                    nameLen += 8
                }
            }
            val semi = pos + nameLen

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
                    items[hashIndex] = R10Item(buf.copyOfRange(pos, semi), R10Stats(temp, temp, temp.toLong(), 1))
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

    val result = mutableMapOf<String, R10Stats>()
    for (item in items) {
        if (item == null) continue
        result[item.key.toGoString()] = item.stat
    }
    resultsCh.send(result)
}

/** The little-endian 64-bit word at `b[i]`; Go compiles the eight byte reads into one load, after eight bounds checks. */
private fun wordAt(b: ByteArray, i: Int): ULong =
    b[i].toUByte().toULong() or
        (b[i + 1].toUByte().toULong() shl 8) or
        (b[i + 2].toUByte().toULong() shl 16) or
        (b[i + 3].toUByte().toULong() shl 24) or
        (b[i + 4].toUByte().toULong() shl 32) or
        (b[i + 5].toUByte().toULong() shl 40) or
        (b[i + 6].toUByte().toULong() shl 48) or
        (b[i + 7].toUByte().toULong() shl 56)

private fun calcNameLen(b: ULong): Int = trailingZeros64(b) shr 3

private fun calcHash(word: ULong): ULong = rotateLeft64(word * 0x517cc1b727220a95uL, 17)

private fun semicolonMatchBits(word: ULong): ULong {
    val diff = word xor BROADCAST_SEMICOLON
    return (diff - BROADCAST_0X01) and (diff.inv() and BROADCAST_0X80)
}

private fun maskWord(word: ULong, matchBits: ULong): ULong {
    val mask = matchBits xor (matchBits - 1uL)
    return word and mask
}
