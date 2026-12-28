package eva.sys

/** A small deterministic PRNG (64-bit LCG, top bits), so demo screenshots are the same on every run. */
class Lcg(seed: Long) {
    private var state = seed xor 0x5DEECE66DL

    fun next(): Double {
        state = state * 6364136223846793005L + 1442695040888963407L
        val bits = (state ushr 11) and ((1L shl 53) - 1)
        return bits.toDouble() / (1L shl 53).toDouble()
    }

    fun between(lo: Double, hi: Double): Double = lo + (hi - lo) * next()
}

private class DemoProc(val pid: Int, val ppid: Int, val name: String, val user: String, val uid: Int, val baseCpu: Double, val rss: Long, val threads: Int, val cmd: String)

/**
 * Simulated telemetry with plausible shapes: a CPU that drifts with a few busy cores, memory
 * slowly filling, spiky disk and network. Deterministic for a [seed]; `--demo` uses it.
 */
class DemoSource(seed: Long = 7L, val coreCount: Int = 16) : Source {
    private val rnd = Lcg(seed)
    private var tick = 0
    private val load = DoubleArray(coreCount) { 0.15 }
    private var memShare = 0.46
    private var diskR = 0.0
    private var diskW = 0.0
    private var netU = 0.0
    private var netD = 0.0
    private val gib = 1024L * 1024L * 1024L
    private val mib = 1024L * 1024L
    private val procs: List<DemoProc> = buildProcs()

    private fun buildProcs(): List<DemoProc> {
        val names = listOf(
            "systemd", "kthreadd", "kworker/0:1", "ksoftirqd/0", "rcu_sched", "systemd-journal", "systemd-udevd",
            "dbus-broker", "NetworkManager", "pipewire", "wireplumber", "pipewire-pulse", "sshd", "cupsd",
            "Xwayland", "kwin_wayland", "plasmashell", "konsole", "zsh", "eva-absolute-monitor", "firefox",
            "Web Content", "Isolated Web Co", "RDD Process", "code", "code-helper", "gopls", "go", "java",
            "gradle-daemon", "postgres", "postgres: wal", "redis-server", "dockerd", "containerd", "nginx",
            "syncthing", "spotify", "discord", "steam", "btop", "htop", "tmux: server", "nvim", "rust-analyzer",
            "cargo", "chrome", "chrome_crashpad", "thunderbird", "obs", "pulseaudio", "upowerd", "polkitd",
            "bluetoothd", "chronyd", "irqbalance", "smartd", "udisksd", "accounts-daemon", "gvfsd",
        )
        val out = mutableListOf<DemoProc>()
        for (i in names.indices) {
            val name = names[i]
            val system = i < 8 || name.startsWith("k") && i < 5 || name in listOf("sshd", "cupsd", "dockerd", "containerd", "postgres", "polkitd", "chronyd", "smartd", "udisksd", "accounts-daemon", "upowerd", "irqbalance", "NetworkManager", "bluetoothd")
            val user = if (system) "root" else "pilot"
            val uid = if (system) 0 else 1000
            val ppid = when {
                i == 0 -> 0
                i < 5 -> 2
                name == "Web Content" || name == "Isolated Web Co" || name == "RDD Process" -> 1021
                name == "code-helper" || name == "gopls" -> 1025
                name == "postgres: wal" -> 1031
                name == "zsh" -> 1018
                name == "nvim" || name == "go" -> 1019
                else -> 1
            }
            val pid = if (i == 0) 1 else 1000 + i + 1
            val heavy = name in listOf("firefox", "Web Content", "java", "gradle-daemon", "code", "chrome", "plasmashell", "steam", "rust-analyzer")
            val base = if (heavy) rnd.between(4.0, 38.0) else rnd.between(0.0, 1.6)
            val rss = if (heavy) (rnd.between(300.0, 2400.0) * mib).toLong() else (rnd.between(2.0, 160.0) * mib).toLong()
            val threads = if (heavy) (rnd.between(20.0, 120.0)).toInt() else (rnd.between(1.0, 12.0)).toInt()
            out.add(DemoProc(pid, ppid, name, user, uid, base, rss, threads, "/usr/bin/" + name.replace(" ", "-").lowercase() + " --profile default"))
        }
        // The "zsh" and "firefox" entries above are referenced by PID as parents (1018, 1019, 1021, ...).
        return out
    }

    override fun sample(): Snapshot {
        tick++
        var sum = 0.0
        val cores = mutableListOf<Double>()
        for (i in 0 until coreCount) {
            val target = if (i == 2 || i == 7 || i == 11) 0.72 else if (i % 5 == 0) 0.35 else 0.12
            load[i] = clamp01(load[i] + (target - load[i]) * 0.3 + rnd.between(-0.12, 0.12))
            if (i == 7 && tick % 9 < 3) load[i] = 0.97
            cores.add(load[i])
            sum += load[i]
        }
        memShare = clamp01(memShare + rnd.between(-0.004, 0.006))
        diskR = if (rnd.next() < 0.25) rnd.between(5.0, 180.0) * mib else diskR * 0.6
        diskW = if (rnd.next() < 0.2) rnd.between(2.0, 90.0) * mib else diskW * 0.55
        netD = clampMin(netD * 0.7 + (if (rnd.next() < 0.4) rnd.between(0.2, 12.0) * mib else 0.0))
        netU = clampMin(netU * 0.7 + (if (rnd.next() < 0.3) rnd.between(0.05, 2.5) * mib else 0.0))
        val total = 31.8 * gib
        val used = (total * memShare).toLong()
        val mem = MemInfo(
            total = total.toLong(),
            used = used,
            available = total.toLong() - used,
            free = (total * 0.12).toLong(),
            cached = (4.7 * gib).toLong(),
            buffers = (0.4 * gib).toLong(),
            shared = (0.9 * gib).toLong(),
            swapTotal = 8L * gib,
            swapUsed = (1.3 * gib).toLong(),
        )
        val ps = procs.map {
            ProcInfo(
                pid = it.pid,
                ppid = it.ppid,
                name = it.name,
                user = it.user,
                uid = it.uid,
                cpu = clampMin(it.baseCpu * rnd.between(0.6, 1.4)),
                rss = it.rss,
                vms = it.rss * 4,
                threads = it.threads,
                state = if (it.baseCpu > 10.0) "R" else if (it.name.startsWith("kworker")) "I" else "S",
                cmdline = it.cmd,
                started = 1766200000000L + it.pid * 1000L,
            )
        }
        return Snapshot(
            time = 1766300000000L + tick * 1000L,
            hostname = "geofront-07",
            kernel = "6.18.2-demo",
            cpuModel = "SIMULATED 16-CORE REACTOR",
            cpuTotal = sum / coreCount,
            cores = cores,
            mem = mem,
            disks = listOf(
                DiskInfo("/", "/dev/nvme0n1p2", "btrfs", (930.0 * gib).toLong(), (612.0 * gib).toLong()),
                DiskInfo("/boot", "/dev/nvme0n1p1", "vfat", (1.0 * gib).toLong(), (0.31 * gib).toLong()),
                DiskInfo("/home", "/dev/sda1", "ext4", (1830.0 * gib).toLong(), (1650.0 * gib).toLong()),
                DiskInfo("/mnt/archive", "/dev/sdb1", "xfs", (3720.0 * gib).toLong(), (1210.0 * gib).toLong()),
            ),
            diskRead = diskR,
            diskWrite = diskW,
            net = listOf(NetIface("eth0", netU, netD, 4L * gib, 61L * gib)),
            netUp = netU,
            netDown = netD,
            procs = ps,
            uptime = 3L * 86400L + 4L * 3600L + 12L * 60L + 55L + tick,
            load1 = sum / coreCount * 16.0 * 0.9,
            load5 = 4.12,
            load15 = 3.87,
            myUid = 1000,
        )
    }
}

private fun clamp01(v: Double): Double = if (v < 0.0) 0.0 else if (v > 1.0) 1.0 else v

private fun clampMin(v: Double): Double = if (v < 0.0) 0.0 else v
