package natsgokt.server

import go.net.Conn
import go.net.dial
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.seconds
import kotlin.test.assertEquals
import natsgokt.config.ServerOptionsBuilder
import natsgokt.config.serverOptions
import natsgokt.testkit.Session
import natsgokt.testkit.session

// Server fixtures live in natsgokt.server: natsgokt.testkit is used by the protocol tests, and a testkit that imported the server
// would be an import cycle for Go (protocol tests -> testkit -> server -> protocol).

/** A server on a free port of 127.0.0.1 for the duration of [test]; [configure] adds DSL settings. */
inline fun withServer(configure: ServerOptionsBuilder.() -> Unit = {}, test: (RunningServer) -> Unit) {
    val running = Server(serverOptions { listen("127.0.0.1", 0); configure() }).start()
    try {
        test(running)
    } finally {
        running.shutdown()
    }
}

/** A raw TCP connection to [server]. */
fun connectTo(server: RunningServer): Conn = dial("tcp", server.address)

/** verbose and pedantic off, headers on, protocol 0 (no async INFO after the first PING). */
const val QUIET_CONNECT = "{\"verbose\":false,\"pedantic\":false,\"headers\":true}"

/** A [Session] on a new TCP connection, `INFO` read and `CONNECT` sent; close its [Session.conn] when done (tests with many). */
fun openClient(server: RunningServer, connectJson: String = QUIET_CONNECT): Session {
    val s = Session(connectTo(server), 2.seconds)
    s.expectInfo()
    s.send("CONNECT $connectJson")
    return s
}

/** A [session] on a new TCP connection to [server], with its `INFO` read and `CONNECT` sent ([connectJson]; null: no `CONNECT`). */
inline fun clientSession(server: RunningServer, connectJson: String? = QUIET_CONNECT, block: Session.() -> Unit) {
    session(connectTo(server)) {
        expectInfo()
        if (connectJson != null) send("CONNECT $connectJson")
        block()
    }
}

/** Polls [condition] every 5 ms until it holds or [timeout] passed; false on timeout. */
inline fun eventually(timeout: go.time.Duration = 2.seconds, condition: () -> Boolean): Boolean {
    val deadline = go.time.now().add(timeout)
    while (go.time.now().before(deadline)) {
        if (condition()) return true
        go.time.sleep(5.milliseconds)
    }
    return condition()
}

/** GET [path] of the monitoring port of [server]: the body as text. */
fun monitorGet(server: RunningServer, path: String): String {
    val response = go.net.http.get("http://${server.monitorAddress}$path")
    try {
        assertEquals(200, response.statusCode, path)
        return go.io.readAll(response.body).decodeToString()
    } finally {
        response.body.close()
    }
}
