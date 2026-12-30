package conduit.golang

import kotlin.time.Duration

/** `time.Duration.String()`: `1h2m3.5s`, `1.25ms`, `850ns`, `0s`. */
internal fun Duration.toGoString(): String {
    val nanos = inWholeNanoseconds
    if (nanos == 0L) return "0s"
    val sign = if (nanos < 0) "-" else ""
    val n = if (nanos < 0) -nanos else nanos
    return sign + when {
        n < 1_000 -> "${n}ns"
        n < 1_000_000 -> decimal(n, 1_000) + "µs"
        n < 1_000_000_000 -> decimal(n, 1_000_000) + "ms"
        else -> {
            val minutes = n / 60_000_000_000
            val seconds = decimal(n % 60_000_000_000, 1_000_000_000) + "s"
            when {
                minutes >= 60 -> "${minutes / 60}h${minutes % 60}m$seconds"
                minutes > 0 -> "${minutes}m$seconds"
                else -> seconds
            }
        }
    }
}

/** `n / unit` without trailing zeros. */
private fun decimal(n: Long, unit: Long): String {
    if (n % unit == 0L) return (n / unit).toString()
    return "${n / unit}." + (n % unit).toString().padStart(unit.toString().length - 1, '0').trimEnd('0')
}
