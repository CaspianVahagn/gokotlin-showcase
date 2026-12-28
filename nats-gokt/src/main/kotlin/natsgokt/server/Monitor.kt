package natsgokt.server

import go.errors.`is`
import go.net.Listener
import go.net.http.Server as HttpServer
import go.net.http.errServerClosed
import go.net.http.pprof
import go.runtime.numCPU
import go.time.Duration
import go.time.Time
import go.time.now
import go.time.since
import go.time.unix
import gokotlin.GoTags
import gokotlin.GoTag
import gokotlin.GoTagNaming
import gokotlin.concurrent.seconds
import gokotlin.http.*
import go.runtime.version as goVersion

/** `/varz`: the server, its limits and the totals (a subset of nats-server's fields, same names). */
@GoTags("json", naming = GoTagNaming.SnakeCase)
class Varz(
    var serverId: String = "",
    var serverName: String = "",
    var version: String = "",
    var proto: Int = 1,
    var go: String = "",
    var host: String = "",
    var port: Int = 0,
    var authRequired: Boolean = false,
    var maxConnections: Int = 0,
    var maxSubscriptions: Int = 0,
    var pingInterval: Duration = Duration(0L),
    var pingMax: Int = 0,
    var httpPort: Int = 0,
    var authTimeout: Double = 0.0,
    var maxControlLine: Long = 0,
    var maxPayload: Long = 0,
    var maxPending: Long = 0,
    var writeDeadline: Duration = Duration(0L),
    var start: Time = Time(),
    var now: Time = Time(),
    var uptime: String = "",
    var cores: Int = 0,
    var connections: Long = 0,
    var totalConnections: Long = 0,
    var subscriptions: Long = 0,
    var inMsgs: Long = 0,
    var outMsgs: Long = 0,
    var inBytes: Long = 0,
    var outBytes: Long = 0,
    var slowConsumers: Long = 0,
    var stalledClients: Long = 0,
)

/** `/connz`: the open connections, oldest first; `?subs=1` adds their subscriptions, `?offset=` / `?limit=` page. */
@GoTags("json", naming = GoTagNaming.SnakeCase)
class Connz(
    var serverId: String = "",
    var now: Time = Time(),
    var numConnections: Int = 0,
    var total: Int = 0,
    var offset: Int = 0,
    var limit: Int = 0,
    var connections: List<ConnInfo> = emptyList(),
)

@GoTags("json", naming = GoTagNaming.SnakeCase)
class ConnInfo(
    var cid: Long = 0,
    var ip: String = "",
    var port: Int = 0,
    var start: Time = Time(),
    var lastActivity: Time = Time(),
    var uptime: String = "",
    var pendingBytes: Int = 0,
    var inMsgs: Long = 0,
    var outMsgs: Long = 0,
    var inBytes: Long = 0,
    var outBytes: Long = 0,
    var subscriptions: Int = 0,
    var name: String = "",
    var lang: String = "",
    var version: String = "",
    @GoTag.Json(omitEmpty = true) var subscriptionsList: List<String> = emptyList(),
)

/** `/subsz`: the number of subscriptions; `?subs=1` lists them. */
@GoTags("json", naming = GoTagNaming.SnakeCase)
class Subsz(
    var serverId: String = "",
    var now: Time = Time(),
    var numSubscriptions: Long = 0,
    @GoTag.Json(omitEmpty = true) var subscriptionsList: List<SubInfo> = emptyList(),
)

@GoTags("json", naming = GoTagNaming.SnakeCase)
class SubInfo(
    var subject: String = "",
    @GoTag.Json("qgroup", omitEmpty = true) var queue: String = "",
    var sid: String = "",
    var msgs: Long = 0,
    var max: Long = 0,
    var cid: Long = 0,
)

@GoTags("json")
class Healthz(var status: String = "ok")

/** The monitoring endpoints; every number is read from atomics or under the owner's lock, never from a goroutine's private state. */
class Monitor(private val server: Server) {
    fun httpServer(): HttpServer = server {
        readHeaderTimeout = 5.seconds
        routes {
            get("/varz") { w, _ -> w.json(varz()) }
            get("/connz") { w, r ->
                val subs = r.query("subs") == "1"
                val offset = r.query("offset")?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                val limit = r.query("limit")?.toIntOrNull()?.coerceIn(1, 1024) ?: 1024
                w.json(connz(subs, offset, limit))
            }
            get("/subsz") { w, r -> w.json(subsz(r.query("subs") == "1")) }
            get("/healthz") { w, _ -> w.json(Healthz()) }
            // the profiles of scripts/pprof.sh (go tool pprof http://host:port/debug/pprof/profile)
            any("/debug/pprof/") { w, r -> pprof.index(w, r) }
            any("/debug/pprof/profile") { w, r -> pprof.profile(w, r) }
            any("/debug/pprof/symbol") { w, r -> pprof.symbol(w, r) }
        }
    }

    fun varz(): Varz {
        val o = server.options
        val s = server.stats
        val l = o.limits
        return Varz(
            serverId = server.id,
            serverName = o.serverName.ifEmpty { server.id },
            version = VERSION,
            go = goVersion(),
            host = o.host,
            port = o.port,
            authRequired = server.authenticator.required,
            maxConnections = l.maxConnections,
            maxSubscriptions = l.maxSubscriptions,
            pingInterval = l.pingInterval,
            pingMax = l.maxPingsOut,
            httpPort = o.httpPort ?: 0,
            authTimeout = l.authTimeout.seconds(),
            maxControlLine = l.maxControlLine.bytes,
            maxPayload = l.maxPayload.bytes,
            maxPending = l.maxPending.bytes,
            writeDeadline = l.writeDeadline,
            start = server.startedAt,
            now = now(),
            uptime = since(server.startedAt).round(1.seconds).toString(),
            cores = numCPU(),
            connections = s.connections.load(),
            totalConnections = s.totalConnections.load(),
            subscriptions = server.sublist.count,
            inMsgs = s.inMsgs.load(),
            outMsgs = s.outMsgs.load(),
            inBytes = s.inBytes.load(),
            outBytes = s.outBytes.load(),
            slowConsumers = s.slowConsumers.load(),
            stalledClients = s.stalledClients.load(),
        )
    }

    fun connz(withSubs: Boolean, offset: Int, limit: Int): Connz {
        val all = server.clients()
        val page = all.drop(offset).take(limit)
        return Connz(
            serverId = server.id,
            now = now(),
            numConnections = page.size,
            total = all.size,
            offset = offset,
            limit = limit,
            connections = page.map { it.info(withSubs) },
        )
    }

    fun subsz(withSubs: Boolean): Subsz {
        val list = if (!withSubs) emptyList() else server.clients().flatMap { c ->
            c.subscriptions().map { SubInfo(it.subject, it.queue ?: "", it.sidText, it.delivered.load(), it.max.load(), c.id) }
        }
        return Subsz(server.id, now(), server.sublist.count, list)
    }

    private fun Client.info(withSubs: Boolean): ConnInfo {
        val (inMsgs, inBytes) = inCounts()
        val (outMsgs, outBytes) = out.counts()
        val host = remote.substringBeforeLast(':')
        return ConnInfo(
            cid = id,
            ip = host.removePrefix("[").removeSuffix("]"),
            port = remote.substringAfterLast(':').toIntOrNull() ?: 0,
            start = startedAt,
            lastActivity = unix(0, lastActivity()),
            uptime = since(startedAt).round(1.seconds).toString(),
            pendingBytes = out.pending,
            inMsgs = inMsgs,
            outMsgs = outMsgs,
            inBytes = inBytes,
            outBytes = outBytes,
            subscriptions = subscriptionCount,
            name = name,
            lang = lang,
            version = clientVersion,
            subscriptionsList = if (withSubs) subscriptions().map { it.subject } else emptyList(),
        )
    }
}

/** `serve` until [HttpServer.close]: the "server closed" error of a normal stop is not a failure of the group. */
fun HttpServer.serveUntilClosed(listener: Listener) {
    try {
        serve(listener)
    } catch (e: GoError) {
        if (!`is`(e, errServerClosed)) throw e
    }
}
