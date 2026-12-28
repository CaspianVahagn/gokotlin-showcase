package tracer

/** SplitMix64: a seed gives the same numbers everywhere, on every machine and in every goroutine. */
class Rng(private var state: Long) {
    /** The next number in 0.0..<1.0. */
    fun next(): Double {
        state += GOLDEN
        return (mixed(state) ushr 11) * ULP
    }
}

private const val GOLDEN = -0x61c8864680b583ebL // 2^64 divided by the golden ratio
private const val ULP = 1.0 / (1L shl 53)

private fun mixed(state: Long): Long {
    var z = state
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
    return z xor (z ushr 31)
}

/** The generator of one pixel: every pixel has its own numbers, so it does not matter who draws it, and when. */
fun rngOf(x: Int, y: Int) = Rng(mixed((x.toLong() shl 32 xor y.toLong()) + GOLDEN))
