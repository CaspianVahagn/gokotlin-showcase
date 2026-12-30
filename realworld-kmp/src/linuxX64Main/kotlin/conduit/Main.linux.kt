package conduit

import androidx.sqlite.SQLiteStatement
import conduit.signals.signals_open
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import platform.posix.EINTR
import platform.posix.errno
import platform.posix.getenv
import platform.posix.read
import platform.posix.write
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.system.exitProcess

@OptIn(ExperimentalNativeApi::class)
fun main(args: Array<String>) {
    exitProcess(runBlocking { main(Platform.programName ?: "realworld-native", args.toList()) })
}

@OptIn(ExperimentalForeignApi::class)
private fun writeAll(descriptor: Int, bytes: ByteArray) = bytes.usePinned { pinned ->
    var done = 0
    while (done < bytes.size) {
        val n = write(descriptor, pinned.addressOf(done), (bytes.size - done).convert())
        if (n > 0) done += n.toInt() else if (errno != EINTR) break
    }
}

actual fun writeStdout(bytes: ByteArray) = writeAll(1, bytes)

actual fun writeStderr(text: String) = writeAll(2, text.encodeToByteArray())

@OptIn(ExperimentalForeignApi::class)
actual fun environmentVariable(name: String): String? = getenv(name)?.toKString()

/** A thread waits at the pipe that the signal handler writes to. */
@OptIn(ExperimentalForeignApi::class, DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
actual class ShutdownSignal {
    private val pipe = signals_open()

    actual suspend fun await() {
        val received = CompletableDeferred<Unit>()
        val thread = newSingleThreadContext("signals")
        thread.dispatch(thread) {
            ByteArray(1).usePinned { while (read(pipe, it.addressOf(0), 1.convert()) < 0 && errno == EINTR) { /* try again */ } }
            received.complete(Unit)
        }
        received.await()
        thread.close()
    }
}

@OptIn(NativeRuntimeApi::class, ExperimentalStdlibApi::class)
actual fun memoryStatistics(): Map<String, Long> {
    val heap = GC.lastGCInfo?.memoryUsageAfter?.get("heap") ?: return emptyMap()
    return mapOf("HeapAlloc" to heap.totalObjectsSizeBytes)
}

/** Not `getText`: the native driver reads it as a C string, which ends at the first U+0000. The bytes of the column are UTF-8. */
actual fun SQLiteStatement.text(index: Int): String = getBlob(index).decodeToString()

actual val ioDispatcher: CoroutineDispatcher = Dispatchers.IO

// ktor-network waits with select(), which knows only descriptors below 1024; above that its loop ends with an exception
actual val maxConnections: Int = 960
