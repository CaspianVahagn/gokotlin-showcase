package conduit

import kotlinx.coroutines.CoroutineDispatcher

/** Writes the bytes to standard output with one system call, unbuffered. */
expect fun writeStdout(bytes: ByteArray)

expect fun writeStderr(text: String)

/** SIGINT and SIGTERM. Creating it replaces the default action, which would end the process at once. */
expect class ShutdownSignal() {
    suspend fun await()
}

/** What the runtime knows about its memory, for `/debug/vars`. */
expect fun memoryStatistics(): Map<String, Long>

/** Where the socket selector may block a thread. */
expect val ioDispatcher: CoroutineDispatcher

/** Connections that are served at once; more wait in the backlog of the socket. */
expect val maxConnections: Int
