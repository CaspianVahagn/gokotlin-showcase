package natsgokt.server

import go.context.background
import go.os.signal.notifyContext
import go.syscall.SIGINT
import go.syscall.SIGTERM
import natsgokt.config.ServerOptionsBuilder
import natsgokt.config.serverOptions
import natsgokt.config.withFlags

/**
 * The program: options from the DSL [block], then the command line [args] on top (`-p`, `-a`, `--http`, `--store`), then the
 * server runs until SIGINT or SIGTERM.
 *
 * ```kotlin
 * fun main() = natsServer {
 *     listen(port = 4222)
 *     limits { maxPayload = 1.MiB }
 * }
 * ```
 */
fun natsServer(args: List<String> = go.os.args.drop(1), block: ServerOptionsBuilder.() -> Unit) {
    val options = serverOptions(block).withFlags(args)
    val (ctx, stop) = notifyContext(background(), SIGINT, SIGTERM)
    try {
        val server = Server(options)
        val listener = server.listen()
        val monitor = options.httpPort?.let { go.net.listen("tcp", "${options.host}:$it") }
        println("nats-gokt $VERSION listening on ${listener.addr()}")
        monitor?.let { println("monitoring on http://${it.addr()}") }
        server.serve(ctx, listener, monitor)
    } finally {
        stop()
    }
}
