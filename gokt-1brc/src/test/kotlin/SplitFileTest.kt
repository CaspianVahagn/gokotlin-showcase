package gokt1brc

import go.os.stat
import kotlin.test.*

// Port of r8_test.go: the parts of splitFile cover the whole file.
@Test
fun splitFileEntire() {
    val path = "../../../testdata/split.txt" // go test runs in gen/cmd/gokt1brc

    val parts = splitFile(path, 4)
    val fileSize = stat(path).size()

    assertEquals(fileSize, parts.sumOf { it.size }, "parts size")
}
