package conduit

import io.ktor.server.application.Application
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.util.logging.LogLevel
import io.ktor.util.logging.Logger

/** CIO. Handlers, and with them the SQLite calls, run on its own choice, Dispatchers.IO. */
actual fun conduitServer(port: Int, module: Application.() -> Unit): EmbeddedServer<*, *> =
    embeddedServer(
        CIO,
        environment = applicationEnvironment { log = Warnings },
        configure = {
            connector { this.port = port }
            // so that a restarted server can take its port again at once, as Netty does
            reuseAddress = true
        },
        module = module,
    )

/** Ktor's logger on Kotlin/Native writes to standard output, which belongs to the log lines of the program. */
private object Warnings : Logger {
    override val level = LogLevel.WARN

    private fun log(message: String, cause: Throwable? = null) =
        writeStderr(if (cause == null) "$message\n" else "$message\n${cause.stackTraceToString()}\n")

    override fun error(message: String) = log(message)
    override fun error(message: String, cause: Throwable) = log(message, cause)
    override fun warn(message: String) = log(message)
    override fun warn(message: String, cause: Throwable) = log(message, cause)
    override fun info(message: String) {}
    override fun info(message: String, cause: Throwable) {}
    override fun debug(message: String) {}
    override fun debug(message: String, cause: Throwable) {}
    override fun trace(message: String) {}
    override fun trace(message: String, cause: Throwable) {}
}
