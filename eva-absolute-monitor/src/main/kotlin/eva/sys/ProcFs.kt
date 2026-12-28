package eva.sys

/*
 * The per-process files of /proc, parsed here instead of through gopsutil's Process: gopsutil reads
 * /proc/<pid>/stat three times, status twice, statm, comm, cmdline and /proc/stat (for the boot time)
 * for every process on every sample. The sampler reads stat and status once, and cmdline only for a
 * process it has not seen yet. The parsers follow gopsutil v4's Linux code, so the values are the same.
 */

/**
 * USER_HZ, the unit of the times in /proc/<pid>/stat. gopsutil takes it from go-sysconf, whose
 * SC_CLK_TCK on Linux is the constant 100 (no cgo, no auxv lookup); `getconf CLK_TCK` says 100 too.
 */
const val CLOCK_TICKS = 100L

/** The fields of `/proc/<pid>/stat` the table needs; times in clock ticks. */
class ProcStat(val state: Char, val ppid: Int, val utime: Long, val stime: Long, val startTicks: Long) {
    /** User + system CPU seconds, computed as gopsutil does (`utime / ticks + stime / ticks`). */
    val cpuSeconds: Double get() = utime.toDouble() / CLOCK_TICKS.toDouble() + stime.toDouble() / CLOCK_TICKS.toDouble()

    /** Start time in milliseconds since the epoch for a boot time of [bootTime] seconds, as gopsutil's CreateTime. */
    fun startedMs(bootTime: Long): Long = startTicks * 1000L / CLOCK_TICKS + bootTime * 1000L
}

/**
 * Parses the text of `/proc/<pid>/stat`, or null when it is malformed. The command name (field 2) is
 * in parentheses and may itself contain spaces and `)`, so the fields are counted from the last `)`.
 */
fun parseProcStat(text: String): ProcStat? {
    val open = text.indexOf('(')
    val close = text.lastIndexOf(')')
    if (open < 0 || close < open || close + 2 > text.length) return null
    var state = '?'
    var ppid = 0L
    var utime = 0L
    var stime = 0L
    var start = 0L
    var i = close + 2
    var field = 3
    val n = text.length
    while (field <= 22) {
        while (i < n && (text[i] == ' ' || text[i] == '\n')) i++
        if (i >= n) return null
        val from = i
        while (i < n && text[i] != ' ' && text[i] != '\n') i++
        when (field) {
            3 -> state = text[from]
            4 -> ppid = text.substring(from, i).toLongOrNull() ?: return null
            14 -> utime = text.substring(from, i).toLongOrNull() ?: return null
            15 -> stime = text.substring(from, i).toLongOrNull() ?: return null
            22 -> start = text.substring(from, i).toLongOrNull() ?: return null
        }
        field++
    }
    return ProcStat(state, ppid.toInt(), utime, stime, start)
}

/** The lines of `/proc/<pid>/status` the table needs. Missing lines (kernel threads have no Vm*) are 0, the UID -1. */
class ProcStatus(val name: String, val state: Char, val uid: Int, val threads: Int, val rss: Long, val vms: Long)

/** Parses the text of `/proc/<pid>/status` (`Key:\tvalue` lines). */
fun parseProcStatus(text: String): ProcStatus {
    var name = ""
    var state = '?'
    var uid = -1
    var threads = 0
    var rss = 0L
    var vms = 0L
    var pos = 0
    val n = text.length
    while (pos < n) {
        var end = text.indexOf('\n', pos)
        if (end < 0) end = n
        val tab = text.indexOf('\t', pos)
        if (tab in pos until end) {
            when {
                keyIs(text, pos, tab, "Name:") -> name = trimSpacesAndTabs(text.substring(tab + 1, end))
                keyIs(text, pos, tab, "State:") -> if (tab + 1 < end) state = text[tab + 1]
                keyIs(text, pos, tab, "Uid:") -> uid = firstNumber(text, tab + 1, end)?.toInt() ?: -1
                keyIs(text, pos, tab, "Threads:") -> threads = firstNumber(text, tab + 1, end)?.toInt() ?: 0
                keyIs(text, pos, tab, "VmRSS:") -> rss = (firstNumber(text, tab + 1, end) ?: 0L) * 1024L
                keyIs(text, pos, tab, "VmSize:") -> vms = (firstNumber(text, tab + 1, end) ?: 0L) * 1024L
            }
        }
        pos = end + 1
    }
    return ProcStatus(name, state, uid, threads, rss, vms)
}

/** [s] without leading and trailing spaces and tabs, as Go's `strings.Trim(s, " \t")`. */
private fun trimSpacesAndTabs(s: String): String = s.trim { it == ' ' || it == '\t' }

/** Whether the line starting at [pos] has the key [key] (with its colon) right before the tab at [tab]. */
private fun keyIs(text: String, pos: Int, tab: Int, key: String): Boolean {
    if (tab - pos != key.length) return false
    for (k in key.indices) if (text[pos + k] != key[k]) return false
    return true
}

/** The first run of digits in [text] between [from] and [to] (spaces and tabs before it skipped), or null. */
private fun firstNumber(text: String, from: Int, to: Int): Long? {
    var i = from
    while (i < to && (text[i] == ' ' || text[i] == '\t')) i++
    var v = 0L
    var digits = 0
    while (i < to && text[i] in '0'..'9') {
        v = v * 10L + (text[i] - '0').toLong()
        digits++
        i++
    }
    return if (digits == 0) null else v
}

/** The command line from the text of `/proc/<pid>/cmdline`: the NUL-separated arguments, empty ones dropped, joined with spaces (gopsutil's Cmdline). */
fun cmdlineOf(raw: String): String = raw.split('\u0000').filter { it.isNotEmpty() }.joinToString(" ")

/**
 * The process name as gopsutil's Name: the kernel's name ([comm], cut at 15 bytes), or for a cut name
 * the base name of the first argument when that starts with it (`gnome-shell-calendar-server`).
 */
fun procName(comm: String, rawCmdline: String): String {
    if (comm.length < 15 || rawCmdline.isEmpty()) return comm
    val trimmed = if (rawCmdline.endsWith("\u0000")) rawCmdline.substring(0, rawCmdline.length - 1) else rawCmdline
    val first = trimmed.split('\u0000')[0]
    val base = baseName(first)
    return if (base.startsWith(comm)) base else comm
}

/** Go's filepath.Base: the last element, trailing slashes removed; "." for an empty path, "/" for only slashes. */
fun baseName(path: String): String {
    if (path.isEmpty()) return "."
    var end = path.length
    while (end > 0 && path[end - 1] == '/') end--
    if (end == 0) return "/"
    return path.substring(path.lastIndexOf('/', end - 1) + 1, end)
}

/**
 * The state column's letter: the kernel's own (R, S, D, Z, T, t, I, ...), which [stateName] spells out.
 * Through gopsutil the table showed B for D (gopsutil says "blocked") and ? for P and X.
 */
fun stateLetterOf(c: Char): String = c.toString()
