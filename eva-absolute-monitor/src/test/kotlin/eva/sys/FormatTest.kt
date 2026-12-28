package eva.sys

import kotlin.test.*

@Test
fun fixedRoundsHalfAwayFromZero() {
    assertEquals("1.50", fixed(1.4999999, 2))
    assertEquals("0.3", fixed(0.25, 1))
    assertEquals("-2.5", fixed(-2.45, 1))
    assertEquals("0.0", fixed(-0.01, 1), "no negative zero")
    assertEquals("12", fixed(11.6, 0))
    assertEquals("3.007", fixed(3.0074, 3))
}

@Test
fun bytesUseBinaryUnits() {
    assertEquals("0 B", formatBytes(0))
    assertEquals("1023 B", formatBytes(1023))
    assertEquals("1.0 KiB", formatBytes(1024))
    assertEquals("1.5 KiB", formatBytes(1536))
    assertEquals("100 MiB", formatBytes(100L * 1024 * 1024))
    assertEquals("1.0 MiB", formatBytes(1024L * 1024 - 1), "1023.999 KiB moves up a unit")
    assertEquals("31.3 GiB", formatBytes(33_607_000_000L))
    assertEquals("-2.0 KiB", formatBytes(-2048))
}

@Test
fun ratesAndPercentages() {
    assertEquals("0 B/s", formatRate(0.2))
    assertEquals("512 B/s", formatRate(511.6))
    assertEquals("1.2 MiB/s", formatRate(1.2 * 1024 * 1024))
    assertEquals("33.3%", formatPct(1.0 / 3.0))
    assertEquals("98%", formatPct(0.98, 0))
}

@Test
fun uptimeShowsDaysFromOneDayOn() {
    assertEquals("00:00:59", formatUptime(59))
    assertEquals("01:01:01", formatUptime(3661))
    assertEquals("2d 07:48:24", formatUptime(2 * 86400L + 7 * 3600 + 48 * 60 + 24))
    assertEquals("00:00:00", formatUptime(-4))
}

@Test
fun padding() {
    assertEquals("07", pad2(7))
    assertEquals("12", pad2(12))
    assertEquals("  ab", padStart("ab", 4))
    assertEquals("abcdef", padStart("abcdef", 4))
    assertEquals("03", idx2(3))
}
