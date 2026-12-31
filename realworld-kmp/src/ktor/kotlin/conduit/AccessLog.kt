package conduit

import conduit.golang.Logger
import conduit.golang.toGoString
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.queryString
import io.ktor.util.AttributeKey
import kotlin.time.TimeMark
import kotlin.time.TimeSource

class AccessLogConfig {
    lateinit var logger: Logger
}

private val Started = AttributeKey<TimeMark>("started")

/** One line per request with the fields of the other programs. Ktor's CallLogging plugin exists on the JVM only. */
val AccessLog = createApplicationPlugin("AccessLog", ::AccessLogConfig) {
    val log = pluginConfig.logger
    onCall { call -> call.attributes.put(Started, TimeSource.Monotonic.markNow()) }
    // the last point where a hook can suspend, as the logger does; the response is written right after
    on(ResponseBodyReadyForSend) { call, content ->
        val connection = call.request.local
        log.info("accessed",
            "latency" to (call.attributes.getOrNull(Started)?.elapsedNow()?.toGoString() ?: ""),
            "method" to call.request.httpMethod.value,
            "path" to decoded(call.request.path()),
            "query" to call.request.queryString(),
            "ip" to "${connection.remoteAddress}:${connection.remotePort}",
            "status" to ((content.status ?: call.response.status())?.value ?: 200),
            "bytes" to (content.contentLength ?: 0L))
    }
}

/** The path as the other programs log it; one with a broken escape stays as it came. */
private fun decoded(path: String): String = try {
    path.decodeURLPart()
} catch (e: URLDecodeException) {
    path
}
