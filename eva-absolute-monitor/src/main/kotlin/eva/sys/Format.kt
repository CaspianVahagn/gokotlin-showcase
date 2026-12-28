package eva.sys

/** [v] with exactly [decimals] decimals (half away from zero), no exponent. */
fun fixed(v: Double, decimals: Int): String {
    if (v.isNaN()) return "NaN"
    var scale = 1L
    repeat(decimals) { scale *= 10 }
    val neg = v < 0.0
    val a = if (neg) -v else v
    val scaled = (a * scale + 0.5).toLong()
    val whole = scaled / scale
    val frac = scaled % scale
    val sb = StringBuilder()
    if (neg && scaled != 0L) sb.append('-')
    sb.append(whole)
    if (decimals > 0) {
        sb.append('.')
        val f = frac.toString()
        repeat(decimals - f.length) { sb.append('0') }
        sb.append(f)
    }
    return sb.toString()
}

private val UNITS = listOf("B", "KiB", "MiB", "GiB", "TiB", "PiB")

/** Binary-prefixed size: `512 B`, `1.5 KiB`, `10.6 GiB`, `128 GiB` (one decimal below 100). */
fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "-" + formatBytes(-bytes)
    if (bytes < 1024) return "$bytes B"
    var v = bytes.toDouble()
    var u = 0
    while (v >= 1024.0 && u < UNITS.size - 1) {
        v /= 1024.0
        u++
    }
    // 1023.96 KiB would print as 1024.0 KiB: move up a unit instead.
    if (v >= 1023.95 && u < UNITS.size - 1) {
        v /= 1024.0
        u++
    }
    val num = if (v < 100.0) fixed(v, 1) else fixed(v, 0)
    return num + " " + UNITS[u]
}

/** A rate in bytes per second: `0 B/s`, `1.2 MiB/s`. */
fun formatRate(bytesPerSecond: Double): String {
    if (bytesPerSecond < 0.5) return "0 B/s"
    return formatBytes((bytesPerSecond + 0.5).toLong()) + "/s"
}

/** A share 0..1 as a percentage: `33.3%` (one decimal) or `33%`. */
fun formatPct(share: Double, decimals: Int = 1): String = fixed(share * 100.0, decimals) + "%"

/** `HH:MM:SS`, with `Nd ` in front from one day on. */
fun formatUptime(seconds: Long): String {
    val s = if (seconds < 0) 0L else seconds
    val days = s / 86400
    val h = (s % 86400) / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    val hms = pad2(h) + ":" + pad2(m) + ":" + pad2(sec)
    return if (days > 0) "${days}d $hms" else hms
}

fun pad2(v: Long): String = if (v < 10) "0$v" else v.toString()

/** [s] right-aligned in [width] characters (runes). */
fun padStart(s: String, width: Int): String {
    val n = s.runeCount()
    if (n >= width) return s
    val sb = StringBuilder()
    repeat(width - n) { sb.append(' ') }
    sb.append(s)
    return sb.toString()
}

/** Two-digit index label: `00`, `07`, `12`, `108`. */
fun idx2(i: Int): String = if (i < 10) "0$i" else i.toString()
