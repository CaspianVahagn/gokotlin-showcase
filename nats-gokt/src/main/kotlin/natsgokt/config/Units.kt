package natsgokt.config

/** A number of bytes: `1.MiB`, `64.KiB`, `512.bytes`. Plain `Long` in Go (a value class over one property is its named type). */
value class ByteSize(val bytes: Long) {
    operator fun compareTo(other: ByteSize): Int = bytes.compareTo(other.bytes)

    override fun toString(): String = when {
        bytes >= GIB && bytes % GIB == 0L -> "${bytes / GIB} GiB"
        bytes >= MIB && bytes % MIB == 0L -> "${bytes / MIB} MiB"
        bytes >= KIB && bytes % KIB == 0L -> "${bytes / KIB} KiB"
        else -> "$bytes B"
    }
}

const val KIB = 1024L
const val MIB = 1024L * 1024
const val GIB = 1024L * 1024 * 1024

inline val Int.bytes: ByteSize get() = ByteSize(toLong())
inline val Int.KiB: ByteSize get() = ByteSize(this * KIB)
inline val Int.MiB: ByteSize get() = ByteSize(this * MIB)
inline val Int.GiB: ByteSize get() = ByteSize(this * GIB)
