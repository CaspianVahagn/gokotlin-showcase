package gokt1brc

import go.bytes.Buffer
import kotlin.test.*

// The block readers (r6, r7, r9) look for ';' only up to the last newline of the block: a blank line at the end is not a station.
@Test
fun blankLineAtEndOfFile() {
    val path = "../../../testdata/blank-line.txt" // go test runs in gen/cmd/gokt1brc
    maxGoroutines = 1

    for (revision in listOf(6, 7, 9)) {
        val output = Buffer()
        revisionFuncs[revision - 1](path, output)

        assertEquals("{a=1.0/2.0/3.0, b=-2.5/-2.5/-2.5}\n", output.string(), "r$revision")
    }
}
