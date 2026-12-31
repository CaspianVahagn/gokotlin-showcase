package conduit

import conduit.golang.FlagExit
import conduit.golang.Flags
import conduit.golang.Logger
import conduit.sqlite.Database
import io.ktor.server.application.Application
import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.CancellationException

/** Netty on the JVM, CIO on Kotlin/Native. */
expect fun conduitServer(port: Int, module: Application.() -> Unit): EmbeddedServer<*, *>

/** Runs the program and returns its exit code; [program] is the name that the usage text shows. */
suspend fun main(program: String, args: List<String>): Int = try {
    run(program, args, Embedded.VERSION)
    0
} catch (e: FlagExit) {
    writeStdout(e.output.encodeToByteArray())
    e.code
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    writeStderr("${e.message}\n")
    1
}

private suspend fun run(program: String, args: List<String>, version: String) {
    var port = 8080uL
    var jwtSecret = "default-secret"
    var dbPath = ""
    val flags = Flags(program)
    flags.uint("port", port, "port for HTTP API") { port = it }
    flags.string("jwt-secret", jwtSecret, "JWT signing secret") { jwtSecret = it }
    flags.string("db", dbPath, "database connection string (empty for in-memory)") { dbPath = it }
    flags.parse(args)

    val log = Logger()
    val db = Database.open(dbPath, environmentVariable("REALWORLD_CONNECTIONS") ?: "")
    try {
        db.executeScript(Embedded.SCHEMA)
        log.info("server started", "port" to port, "version" to version)
        if (port > 65535uL) throw Exception("listen tcp: address $port: invalid port")
        val server = conduitServer(port.toInt()) { conduit(db, jwtSecret, version, log) }
        server.startSuspend(wait = false)
        // only after the start: on Kotlin/Native, Ktor installs signal handlers of its own when it starts
        val signal = ShutdownSignal()

        signal.await()
        log.info("shutting down server")
        server.stopSuspend(gracePeriodMillis = 1_000, timeoutMillis = 10_000)
    } finally {
        db.close()
    }
}
