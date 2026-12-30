@file:JvmName("MainJvmKt")

package conduit

import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import sun.misc.Signal
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    exitProcess(runBlocking { main(programName(), args.toList()) })
}

/** The launcher script passes its own name; a native image finds it as Go does, in the first argument of the process. */
private fun programName(): String =
    System.getProperty("conduit.program")
        ?: if (System.getProperty("org.graalvm.nativeimage.imagecode") != null) Files.readString(Path.of("/proc/self/cmdline")).substringBefore('\u0000')
        else "realworld.jar"

private val stdout = FileOutputStream(FileDescriptor.out)

actual fun writeStdout(bytes: ByteArray) = stdout.write(bytes)

actual fun writeStderr(text: String) = System.err.print(text)

actual fun environmentVariable(name: String): String? = System.getenv(name)

actual class ShutdownSignal {
    private val received = CompletableDeferred<Unit>()

    init {
        for (name in listOf("INT", "TERM")) Signal.handle(Signal(name)) { received.complete(Unit) }
    }

    actual suspend fun await() = received.await()
}

actual fun memoryStatistics(): Map<String, Long> = Runtime.getRuntime().run {
    mapOf("HeapAlloc" to totalMemory() - freeMemory(), "HeapSys" to totalMemory(), "HeapMax" to maxMemory())
}

actual fun SQLiteStatement.text(index: Int): String = getText(index)

actual val ioDispatcher: CoroutineDispatcher = Dispatchers.IO

actual val maxConnections: Int = Int.MAX_VALUE
