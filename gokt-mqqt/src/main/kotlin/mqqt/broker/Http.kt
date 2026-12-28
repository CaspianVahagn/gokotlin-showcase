package mqqt.broker

import go.context.Context
import go.net.Listener
import go.net.http.errServerClosed
import go.net.http.pprof.cmdline
import go.net.http.pprof.index
import go.net.http.pprof.profile
import go.net.http.pprof.symbol
import go.net.http.pprof.trace
import gokotlin.GoTags
import gokotlin.concurrent.onDone
import gokotlin.concurrent.seconds
import gokotlin.http.*

/** The JSON of `GET /stats`. */
@GoTags("json")
class StatsSnapshot(
    val version: String,
    val uptimeSeconds: Long,
    val clientsConnected: Long,
    val clientsMaximum: Long,
    val clientsTotal: Long,
    val sessions: Int,
    val subscriptions: Long,
    val retained: Int,
    val messagesReceived: Long,
    val messagesSent: Long,
    val messagesDropped: Long,
    val packetsReceived: Long,
    val packetsSent: Long,
    val bytesReceived: Long,
    val bytesSent: Long,
    val slowDisconnects: Long,
    val hookFailures: Long,
)

fun Broker.snapshot(): StatsSnapshot = StatsSnapshot(
    BROKER_VERSION, stats.uptimeSeconds, stats.clientsConnected.load(), stats.clientsMaximum.load(), stats.clientsTotal.load(),
    sessionCount, subscriptions.size, retained.size, stats.messagesReceived.load(), stats.messagesSent.load(),
    stats.messagesDropped.load(), stats.packetsReceived.load(), stats.packetsSent.load(), stats.bytesReceived.load(),
    stats.bytesSent.load(), stats.slowDisconnects.load(), stats.hookFailures.load(),
)

/** Serves `/stats` (and `net/http/pprof` with `pprof = true`) on [ln] until [ctx] ends. */
fun Broker.runHttp(ctx: Context, ln: Listener) {
    val srv = server {
        readHeaderTimeout = 5.seconds
        routes {
            get("/stats") { w, _ -> w.json(snapshot()) }
            if (options.pprof) {
                any("/debug/pprof/") { w, r -> index(w, r) }
                any("/debug/pprof/cmdline") { w, r -> cmdline(w, r) }
                any("/debug/pprof/profile") { w, r -> profile(w, r) }
                any("/debug/pprof/symbol") { w, r -> symbol(w, r) }
                any("/debug/pprof/trace") { w, r -> trace(w, r) }
            }
        }
    }
    kotlin.go {
        select { onDone(ctx) { } }
        srv.closeResult()
    }
    try {
        srv.serve(ln)
    } catch (e: GoError) {
        if (e.err != errServerClosed) throw e
    }
}
