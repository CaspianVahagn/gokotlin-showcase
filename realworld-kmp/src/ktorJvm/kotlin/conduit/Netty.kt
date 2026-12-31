package conduit

import io.ktor.server.application.Application
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty

/** Netty with its defaults. Handlers, and with them the SQLite calls, run on its call group: one thread per CPU of the process. */
actual fun conduitServer(port: Int, module: Application.() -> Unit): EmbeddedServer<*, *> =
    embeddedServer(Netty, port = port, module = module)
