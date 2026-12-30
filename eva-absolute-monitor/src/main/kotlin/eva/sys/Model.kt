package eva.sys

/** A fixed-capacity ring of the latest values (oldest first when read). */
class History(val capacity: Int) {
    private val data = DoubleArray(if (capacity < 1) 1 else capacity)
    private var head = 0
    var size: Int = 0
        private set

    fun push(v: Double) {
        data[head] = v
        head = (head + 1) % data.size
        if (size < data.size) size++
    }

    /** The [i]-th value, 0 = oldest. */
    operator fun get(i: Int): Double {
        if (i < 0 || i >= size) throw IndexOutOfBoundsException("history index $i of $size")
        val start = (head - size + data.size) % data.size
        return data[(start + i) % data.size]
    }

    fun last(): Double = if (size == 0) 0.0 else get(size - 1)

    fun max(): Double {
        var m = 0.0
        for (i in 0 until size) if (get(i) > m) m = get(i)
        return m
    }

    /** The values, oldest first, padded at the front with zeros to [capacity] (a graph that fills from the right). */
    fun padded(): DoubleArray {
        val out = DoubleArray(data.size)
        val pad = data.size - size
        for (i in 0 until size) out[pad + i] = get(i)
        return out
    }

    fun clear() {
        head = 0
        size = 0
    }
}

/** Cumulative CPU time of one CPU (or all): busy and total jiffies-equivalent seconds. */
data class CpuTimes(val busy: Double, val total: Double)

/** Busy share 0..1 between two cumulative samples; 0 when the counters did not advance or went back. */
fun cpuUsage(prev: CpuTimes, cur: CpuTimes): Double {
    val dt = cur.total - prev.total
    val db = cur.busy - prev.busy
    if (dt <= 0.0 || db < 0.0) return 0.0
    val u = db / dt
    return if (u > 1.0) 1.0 else u
}

/** Bytes per second between two cumulative counters; a counter that went back (reset, wrap) is 0. */
fun rate(prev: Long, cur: Long, seconds: Double): Double {
    if (seconds <= 0.0 || cur < prev) return 0.0
    return (cur - prev).toDouble() / seconds
}

data class MemInfo(
    val total: Long = 0,
    val used: Long = 0,
    val available: Long = 0,
    val free: Long = 0,
    val cached: Long = 0,
    val buffers: Long = 0,
    val shared: Long = 0,
    val swapTotal: Long = 0,
    val swapUsed: Long = 0,
) {
    val usedShare: Double get() = if (total > 0) used.toDouble() / total else 0.0
    val swapShare: Double get() = if (swapTotal > 0) swapUsed.toDouble() / swapTotal else 0.0
}

data class DiskInfo(
    val mount: String,
    val device: String,
    val fsType: String,
    val total: Long,
    val used: Long,
) {
    val share: Double get() = if (total > 0) used.toDouble() / total else 0.0
}

data class NetIface(val name: String, val up: Double, val down: Double, val totalUp: Long, val totalDown: Long)

data class ProcInfo(
    val pid: Int,
    val ppid: Int,
    val name: String,
    val user: String,
    val uid: Int,
    /** Percent of one CPU, like top (can exceed 100 on several cores). */
    val cpu: Double,
    val rss: Long,
    val vms: Long,
    val threads: Int,
    /** One-letter state: R running, S sleeping, D disk wait, Z zombie, T stopped, I idle. */
    val state: String,
    val cmdline: String,
    /** Start time, Unix milliseconds. */
    val started: Long,
)

/** One sample of the whole system. Immutable: the sampler goroutine hands it to the UI. */
data class Snapshot(
    /** Unix milliseconds. */
    val time: Long = 0,
    val hostname: String = "",
    val kernel: String = "",
    val cpuModel: String = "",
    /** 0..1 */
    val cpuTotal: Double = 0.0,
    /** 0..1 per logical core */
    val cores: List<Double> = emptyList(),
    val mem: MemInfo = MemInfo(),
    val disks: List<DiskInfo> = emptyList(),
    val diskRead: Double = 0.0,
    val diskWrite: Double = 0.0,
    val net: List<NetIface> = emptyList(),
    val netUp: Double = 0.0,
    val netDown: Double = 0.0,
    val procs: List<ProcInfo> = emptyList(),
    val uptime: Long = 0,
    val load1: Double = 0.0,
    val load5: Double = 0.0,
    val load15: Double = 0.0,
    val myUid: Int = -1,
    /** The parts of this sample that could not be read; their values are empty or zero. */
    val faults: List<Fault> = emptyList(),
)

/** A part of a sample that could not be read, and why. */
data class Fault(val part: String, val message: String)

fun faultOf(part: String, e: Exception): Fault = Fault(part, e.message ?: "unknown error")

/** How many samples in a row a part must fail before the user is told: a single failure is a race in /proc or a vanished mount. */
const val FAULT_SAMPLES = 3

/** Counts the failures in a row of every part; [observe] is called once per sample. */
class FaultStreaks {
    private var streaks: Map<String, Int> = emptyMap()

    /** The text to show for the parts of [faults] that failed [FAULT_SAMPLES] times in a row, "" for none. */
    fun observe(faults: List<Fault>): String {
        val next = mutableMapOf<String, Int>()
        for (f in faults) next[f.part] = (streaks[f.part] ?: 0) + 1
        streaks = next
        val lasting = faults.filter { (next[it.part] ?: 0) >= FAULT_SAMPLES }
        if (lasting.isEmpty()) return ""
        val first = lasting[0]
        val more = if (lasting.size > 1) " (+" + (lasting.size - 1).toString() + " MORE)" else ""
        return "SAMPLE FAILED // " + first.part + more + ": " + first.message.replace('\n', ' ').uppercase()
    }
}

/** A state letter in words. */
fun stateName(s: String): String = when (s) {
    "R" -> "RUNNING"
    "S" -> "SLEEPING"
    "D" -> "DISK WAIT"
    "Z" -> "ZOMBIE"
    "T" -> "STOPPED"
    "t" -> "TRACED"
    "I" -> "IDLE"
    "W" -> "PAGING"
    "X" -> "DEAD"
    else -> if (s.isEmpty()) "UNKNOWN" else s.uppercase()
}
