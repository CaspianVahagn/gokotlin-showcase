package eva.sys

import go.github.com.shirou.gopsutil.v4.cpu.times as cpuTimes
import go.github.com.shirou.gopsutil.v4.cpu.info as cpuInfo
import go.github.com.shirou.gopsutil.v4.cpu.TimesStat
import go.github.com.shirou.gopsutil.v4.mem.virtualMemory
import go.github.com.shirou.gopsutil.v4.mem.swapMemory
import go.github.com.shirou.gopsutil.v4.disk.partitions
import go.github.com.shirou.gopsutil.v4.disk.usage
import go.github.com.shirou.gopsutil.v4.disk.ioCounters as diskIoCounters
import go.github.com.shirou.gopsutil.v4.net.ioCounters as netIoCounters
import go.github.com.shirou.gopsutil.v4.host.info as hostInfo
import go.github.com.shirou.gopsutil.v4.host.uptime
import go.github.com.shirou.gopsutil.v4.load.avg
import go.github.com.shirou.gopsutil.v4.host.bootTime
import go.github.com.shirou.gopsutil.v4.process.pids
import go.os.getuid
import go.os.user.lookupId
import gokotlin.fs.readTextOrNull
import go.time.now as timeNow

/** The source of snapshots: the real system, or the demo simulator. */
interface Source {
    fun sample(): Snapshot
}

/** Reads the system through gopsutil and turns cumulative counters into rates and shares. */
class SystemSource : Source {
    private var prevTime = 0L
    private var prevTotal: CpuTimes? = null
    private var prevCores: List<CpuTimes> = emptyList()
    private var prevDiskRead = 0L
    private var prevDiskWrite = 0L
    private val prevNet = mutableMapOf<String, Long>()
    private val prevProcCpu = mutableMapOf<Int, Double>()
    private val users = mutableMapOf<Int, String>()

    /** What is stable per process (name, command line, start time), by PID; see [readProcs]. */
    private val procCache = mutableMapOf<Int, ProcEntry>()

    /** Seconds since the epoch at boot, read once (gopsutil's CreateTime re-reads /proc/stat for it on every call). */
    private var boot = -1L
    private var cpuModel = ""
    private var hostname = ""
    private var kernel = ""
    private val myUid = getuid()

    override fun sample(): Snapshot {
        val now = timeNow().unixMilli()
        val seconds = if (prevTime == 0L) 0.0 else (now - prevTime) / 1000.0
        prevTime = now
        if (cpuModel.isEmpty()) loadStatic()

        // CPU: total and per core from cumulative times.
        val faults = mutableListOf<Fault>()
        var total = 0.0
        val cores = mutableListOf<Double>()
        try {
            val all = cpuTimes(false)
            if (all.isNotEmpty()) {
                val cur = toTimes(all[0])
                val prev = prevTotal
                if (prev != null) total = cpuUsage(prev, cur)
                prevTotal = cur
            }
            val per = cpuTimes(true)
            val curCores = per.map { toTimes(it) }
            for (i in curCores.indices) {
                cores.add(if (i < prevCores.size) cpuUsage(prevCores[i], curCores[i]) else 0.0)
            }
            prevCores = curCores
        } catch (e: Exception) {
            // No CPU data this round; the panel shows zeros.
            faults.add(faultOf("CPU", e))
        }

        var mem = MemInfo()
        try {
            val vm = virtualMemory()
            val sw = swapMemory()
            mem = MemInfo(
                total = vm.total.toLong(),
                used = vm.used.toLong(),
                available = vm.available.toLong(),
                free = vm.free.toLong(),
                cached = vm.cached.toLong(),
                buffers = vm.buffers.toLong(),
                shared = vm.shared.toLong(),
                swapTotal = sw.total.toLong(),
                swapUsed = sw.used.toLong(),
            )
        } catch (e: Exception) {
            faults.add(faultOf("MEMORY", e))
        }

        val disks = readDisks(faults)
        var readRate = 0.0
        var writeRate = 0.0
        try {
            var r = 0L
            var w = 0L
            for ((name, c) in diskIoCounters()) {
                // Whole devices only: partitions (sda1, nvme0n1p1) would count twice.
                if (isPartitionName(name)) continue
                r += c.readBytes.toLong()
                w += c.writeBytes.toLong()
            }
            if (prevDiskRead > 0L || prevDiskWrite > 0L) {
                readRate = rate(prevDiskRead, r, seconds)
                writeRate = rate(prevDiskWrite, w, seconds)
            }
            prevDiskRead = r
            prevDiskWrite = w
        } catch (e: Exception) {
            faults.add(faultOf("DISK IO", e))
        }

        val ifaces = mutableListOf<NetIface>()
        var up = 0.0
        var down = 0.0
        try {
            for (c in netIoCounters(true)) {
                if (!isPhysicalNic(c.name)) continue
                val sent = c.bytesSent.toLong()
                val recv = c.bytesRecv.toLong()
                val ps = prevNet[c.name + "/tx"]
                val pr = prevNet[c.name + "/rx"]
                val u = if (ps != null) rate(ps, sent, seconds) else 0.0
                val d = if (pr != null) rate(pr, recv, seconds) else 0.0
                prevNet[c.name + "/tx"] = sent
                prevNet[c.name + "/rx"] = recv
                up += u
                down += d
                ifaces.add(NetIface(c.name, u, d, sent, recv))
            }
        } catch (e: Exception) {
            faults.add(faultOf("NETWORK", e))
        }

        val procs = readProcs(seconds, faults)

        var up1 = 0L
        var l1 = 0.0
        var l5 = 0.0
        var l15 = 0.0
        try {
            up1 = uptime().toLong()
            val l = avg()
            l1 = l.load1
            l5 = l.load5
            l15 = l.load15
        } catch (e: Exception) {
            faults.add(faultOf("LOAD", e))
        }

        return Snapshot(
            time = now,
            hostname = hostname,
            kernel = kernel,
            cpuModel = cpuModel,
            cpuTotal = total,
            cores = cores,
            mem = mem,
            disks = disks,
            diskRead = readRate,
            diskWrite = writeRate,
            net = ifaces.sortedBy { it.name },
            netUp = up,
            netDown = down,
            procs = procs,
            uptime = up1,
            load1 = l1,
            load5 = l5,
            load15 = l15,
            myUid = myUid,
            faults = faults,
        )
    }

    private fun loadStatic() {
        try {
            val infos = cpuInfo()
            cpuModel = if (infos.isNotEmpty()) infos[0].modelName.trim() else "CPU"
        } catch (e: Exception) {
            cpuModel = "CPU"
        }
        try {
            val h = hostInfo()
            hostname = h.hostname
            kernel = h.kernelVersion
        } catch (e: Exception) {
        }
    }

    private fun readDisks(faults: MutableList<Fault>): List<DiskInfo> {
        val out = mutableListOf<DiskInfo>()
        try {
            val seen = mutableSetOf<String>()
            for (p in partitions(false)) {
                if (!isRealFs(p.fstype, p.mountpoint)) continue
                if (p.device in seen) continue
                seen.add(p.device)
                try {
                    val u = usage(p.mountpoint)
                    if (u.total.toLong() <= 0L) continue
                    out.add(DiskInfo(p.mountpoint, p.device, p.fstype, u.total.toLong(), u.used.toLong()))
                } catch (e: Exception) {
                    // An unreadable mount (permissions, stale network share) is left out.
                }
            }
        } catch (e: Exception) {
            faults.add(faultOf("STORAGE", e))
        }
        return out.sortedBy { it.mount }
    }

    /**
     * One sample of every process: `/proc/<pid>/stat` and `/proc/<pid>/status` are read once each, the
     * command line only when the PID is new, its start time changed (the PID was reused) or its name
     * changed (an exec), and again while the process is younger than [SETTLE_MS] (programs that rewrite
     * their argv do it right after the start). A process can exit between the listing and any read: it is
     * skipped then.
     */
    private fun readProcs(seconds: Double, faults: MutableList<Fault>): List<ProcInfo> {
        val out = mutableListOf<ProcInfo>()
        val seen = mutableSetOf<Int>()
        val list = try {
            pids()
        } catch (e: Exception) {
            faults.add(faultOf("PROCESSES", e))
            return out
        }
        if (boot < 0L) {
            boot = try {
                bootTime().toLong()
            } catch (e: Exception) {
                0L
            }
        }
        val nowMs = timeNow().unixMilli()
        for (pid in list) {
            val dir = "/proc/" + pid.toString()
            val st = parseProcStat(readTextOrNull("$dir/stat") ?: continue) ?: continue
            val status = parseProcStatus(readTextOrNull("$dir/status") ?: continue)
            var e = procCache[pid]
            // A reused PID is another process: its CPU time does not continue the old one's.
            if (e != null && e.startTicks != st.startTicks) prevProcCpu.remove(pid)
            if (e == null || e.startTicks != st.startTicks || e.comm != status.name || !e.settled) {
                val raw = readTextOrNull("$dir/cmdline") ?: continue
                val started = st.startedMs(boot)
                e = ProcEntry(st.startTicks, status.name, procName(status.name, raw), cmdlineOf(raw), started, nowMs - started >= SETTLE_MS)
                procCache[pid] = e
            }
            val cpuSec = st.cpuSeconds
            val prev = prevProcCpu[pid]
            val cpu = if (prev != null && seconds > 0.0 && cpuSec >= prev) (cpuSec - prev) / seconds * 100.0 else 0.0
            prevProcCpu[pid] = cpuSec
            seen.add(pid)
            // Names are looked up once per UID (gopsutil's Username would parse /etc/passwd for every process on every sample).
            val uid = status.uid
            val user = users.getOrPut(uid) { lookupUser(uid) }
            out.add(
                ProcInfo(
                    pid = pid,
                    ppid = st.ppid,
                    name = e.name,
                    user = user,
                    uid = uid,
                    cpu = cpu,
                    rss = status.rss,
                    vms = status.vms,
                    threads = status.threads,
                    state = stateLetterOf(st.state),
                    cmdline = e.cmdline,
                    started = e.started,
                ),
            )
        }
        // Forget exited processes, so a reused PID starts fresh.
        val gone = prevProcCpu.keys.filter { it !in seen }
        for (pid in gone) prevProcCpu.remove(pid)
        val stale = procCache.keys.filter { it !in seen }
        for (pid in stale) procCache.remove(pid)
        return out
    }
}

/** A process younger than this (ms) has its command line read again on every sample. */
const val SETTLE_MS = 5000L

/** The stable part of a process, valid while its start time ([startTicks]) and kernel name ([comm]) stay the same. */
private class ProcEntry(val startTicks: Long, val comm: String, val name: String, val cmdline: String, val started: Long, val settled: Boolean)

private fun toTimes(t: TimesStat): CpuTimes {
    val idle = t.idle + t.iowait
    val total = t.user + t.nice + t.system + t.idle + t.iowait + t.irq + t.softirq + t.steal
    return CpuTimes(total - idle, total)
}

private fun lookupUser(uid: Int): String {
    if (uid < 0) return "?"
    return try {
        lookupId(uid.toString()).username
    } catch (e: Exception) {
        uid.toString()
    }
}

/** gopsutil reports states as words ("running", "sleep", ...); this is their letter (the sampler reads the kernel's letter itself, see [stateLetterOf]; used to compare with gopsutil). */
fun stateLetter(s: String): String = when (s) {
    "running" -> "R"
    "sleep" -> "S"
    "disk-sleep" -> "D"
    "zombie" -> "Z"
    "stop" -> "T"
    "idle" -> "I"
    "wait" -> "W"
    "lock" -> "L"
    "dead" -> "X"
    "" -> "?"
    else -> if (s.length == 1) s else s.substring(0, 1).uppercase()
}

/** Filesystems worth a bar: not virtual, not a snap / container image mount. */
fun isRealFs(fsType: String, mount: String): Boolean {
    val virtual = listOf("tmpfs", "devtmpfs", "squashfs", "overlay", "proc", "sysfs", "cgroup", "cgroup2", "autofs", "efivarfs", "ramfs", "nsfs", "fuse.portal")
    if (fsType in virtual) return false
    val skip = listOf("/snap/", "/run/", "/sys/", "/proc/", "/dev/", "/var/lib/docker/")
    for (s in skip) if (mount.startsWith(s)) return false
    return true
}

/** `sda1`, `nvme0n1p2`, `mmcblk0p1` are partitions; `sda`, `nvme0n1` are devices. Loop and ram devices are skipped too. */
fun isPartitionName(name: String): Boolean {
    if (name.startsWith("loop") || name.startsWith("ram") || name.startsWith("zram") || name.startsWith("dm-")) return true
    if (name.startsWith("nvme") || name.startsWith("mmcblk")) return name.contains("p") && name.lastIndexOf('p') > name.lastIndexOf('n')
    val last = name[name.length - 1]
    return last in '0'..'9' && (name.startsWith("sd") || name.startsWith("vd") || name.startsWith("hd") || name.startsWith("xvd"))
}

/**
 * Whether [name] is an interface whose traffic counts towards the totals: not loopback and not the
 * virtual ends of containers and bridges (their bytes also cross a real interface, so they would
 * count twice).
 */
fun isPhysicalNic(name: String): Boolean {
    if (name == "lo") return false
    for (prefix in VIRTUAL_NIC_PREFIXES) if (name.startsWith(prefix)) return false
    return true
}

val VIRTUAL_NIC_PREFIXES: List<String> = listOf("veth", "br-", "docker", "virbr", "vnet", "cni", "flannel", "tap")
