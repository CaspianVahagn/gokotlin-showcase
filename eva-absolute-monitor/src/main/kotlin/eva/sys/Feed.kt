package eva.sys

import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.onAfter
import gokotlin.concurrent.withLock
import go.sync.Mutex
import go.sync.atomic.Int64 as AtomicInt64
import go.os.getpid
import go.os.getuid
import go.syscall.kill
import go.syscall.SIGTERM
import go.github.com.shirou.gopsutil.v4.process.newProcess

/**
 * Runs a [Source] on its own goroutine at the refresh rate and hands the newest snapshot to the
 * UI thread through a mutex-guarded slot ([take]); older unread snapshots are dropped. A refresh
 * change wakes the sleeping loop at once.
 */
class Feed(private val source: Source, refreshMs: Int) {
    private val mu = Mutex()
    private var pending: Snapshot? = null
    private val refresh = AtomicInt64()
    private val wake = Chan<Boolean>(1)

    /** Called on the sampler goroutine after each publish (the host's redraw request). */
    var onSample: () -> Unit = {}

    init {
        refresh.store(refreshMs.toLong())
    }

    fun setRefresh(ms: Int) {
        refresh.store(ms.toLong())
        select {
            onSend(wake, true) {}
            default {}
        }
    }

    /** The newest snapshot since the last call, or null. */
    fun take(): Snapshot? = mu.withLock {
        val s = pending
        pending = null
        s
    }

    /** One sample now, on the calling goroutine (screenshot mode). */
    fun sampleNow(): Snapshot = source.sample()

    fun start() {
        go {
            while (true) {
                try {
                    val s = source.sample()
                    mu.withLock { pending = s }
                    onSample()
                } catch (e: Exception) {
                    // A failed sample is skipped; the next one may work (a vanished mount, a race in /proc).
                }
                val ms = refresh.load()
                select {
                    onReceive(wake) { _ -> }
                    onAfter(ms.milliseconds) {}
                }
            }
        }
    }
}

/** The result of a termination request. */
class KillResult(val sent: Boolean, val message: String)

/**
 * Sends SIGTERM (never another signal) to [pid], only when the process belongs to the current user.
 * The owner is read again right before the signal, so a PID reused by another user's process
 * since the table was drawn is refused.
 */
fun terminate(pid: Int): KillResult {
    if (pid <= 1) return KillResult(false, "REFUSED // PID $pid IS PROTECTED")
    if (pid == getpid()) return KillResult(false, "REFUSED // THIS IS THE MONITOR ITSELF")
    val uid = ownerUid(pid) ?: return KillResult(false, "SIGNAL LOST // PROCESS $pid HAS EXITED")
    if (uid != getuid()) return KillResult(false, "REFUSED // PROCESS $pid BELONGS TO UID $uid")
    return try {
        kill(pid, SIGTERM)
        KillResult(true, "SIGTERM SENT // PID $pid")
    } catch (e: Exception) {
        KillResult(false, "SIGNAL FAILED // " + (e.message ?: "unknown error").uppercase())
    }
}

/** The real UID of process [pid], read now (gopsutil's Uids: real, effective, saved, filesystem), or null when it has exited. */
fun ownerUid(pid: Int): Int? = try {
    newProcess(pid).uids().firstOrNull()?.toInt()
} catch (e: Exception) {
    null
}
