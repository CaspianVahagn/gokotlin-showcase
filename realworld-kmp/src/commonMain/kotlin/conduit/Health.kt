package conduit

import conduit.golang.toGoString
import conduit.http.Handler
import conduit.http.Mux
import conduit.http.Response
import conduit.http.json
import conduit.http.textError
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.TimeSource

@Serializable
class HealthResponse(
    @SerialName("Version") val version: String,
    @SerialName("Uptime") val uptime: String,
    @SerialName("LastCommitHash") val lastCommitHash: String,
    @SerialName("LastCommitTime") val lastCommitTime: String,
    @SerialName("DirtyBuild") val dirtyBuild: Boolean,
)

/** Version, uptime and the commit of the build. `scripts/build.sh` passes them to Gradle; the Go toolchain records the commit itself. */
fun handleGetHealth(version: String): Handler {
    val up = TimeSource.Monotonic.markNow()
    val commitTime = Embedded.VCS_TIME.ifEmpty { "0001-01-01T00:00:00Z" }
    return { json(HealthResponse(version, up.elapsedNow().toGoString(), Embedded.VCS_REVISION, commitTime, Embedded.VCS_MODIFIED)) }
}

/** Serves the embedded OpenAPI file; its `${{ VERSION }}` placeholder is replaced by the version. */
fun handleGetOpenAPI(version: String): Handler {
    val body = Embedded.OPENAPI.replaceFirst("\${{ VERSION }}", version).encodeToByteArray()
    return { Response(200, listOf("Content-Type" to "application/yaml"), body) }
}

private const val PLAIN = "text/plain; charset=utf-8"

private fun page(contentType: String, body: String): Handler =
    { Response(null, listOf("Content-Type" to contentType, "X-Content-Type-Options" to "nosniff"), body.encodeToByteArray()) }

/**
 * The debug pages that Go's `expvar` and `net/http/pprof` provide, as far as they exist here: the command line and memory statistics.
 * No target has a profiler that a program can run on itself in the format of pprof, so the profiles say that they are not available.
 */
fun Mux.debugRoutes(commandLine: List<String>) {
    any("/debug/") { textError("404 page not found", 404) }
    any("/debug/vars") {
        val vars = buildJsonObject {
            putJsonArray("cmdline") { commandLine.forEach { add(it) } }
            putJsonObject("memstats") { memoryStatistics().forEach { (name, value) -> put(name, value) } }
        }
        Response(null, listOf("Content-Type" to "application/json; charset=utf-8"), "$vars\n".encodeToByteArray())
    }
    any("/debug/pprof/") { request ->
        if (request.target.path == "/debug/pprof/") {
            page("text/html; charset=utf-8", "<html><head><title>/debug/pprof/</title></head><body>No profiles. <a href=\"cmdline\">cmdline</a></body></html>\n")(request)
        } else {
            Response(404, listOf("Content-Type" to PLAIN, "X-Content-Type-Options" to "nosniff", "X-Go-Pprof" to "1"), "Unknown profile\n".encodeToByteArray())
        }
    }
    any("/debug/pprof/cmdline", page(PLAIN, commandLine.joinToString("\u0000")))
    any("/debug/pprof/symbol", page(PLAIN, "num_symbols: 0\n"))
    for (name in listOf("profile", "trace")) any("/debug/pprof/$name") { textError("$name is not available in this build", 501) }
}
