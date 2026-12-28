package mqqt.config

import go.time.Duration
import gokotlin.concurrent.hours

/** A size in bytes: `256.KiB`, `1.MiB`. A Go `int64` at run time. */
@JvmInline
value class ByteSize(val bytes: Long) : Comparable<ByteSize> {
    override fun compareTo(other: ByteSize): Int = bytes.compareTo(other.bytes)

    override fun toString(): String = when {
        bytes >= MIB && bytes % MIB == 0L -> "${bytes / MIB} MiB"
        bytes >= KIB && bytes % KIB == 0L -> "${bytes / KIB} KiB"
        else -> "$bytes B"
    }
}

private const val KIB = 1024L
private const val MIB = 1024L * 1024L

inline val Int.bytes: ByteSize get() = ByteSize(toLong())
inline val Int.KiB: ByteSize get() = ByteSize(toLong() * 1024L)
inline val Int.MiB: ByteSize get() = ByteSize(toLong() * 1024L * 1024L)

/** Days, next to `gokotlin.concurrent`'s `seconds` ... `hours`. */
inline val Int.days: Duration get() = (this * 24).hours
