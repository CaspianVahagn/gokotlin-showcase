package conduit.http

import conduit.json.encodeGoJson
import kotlinx.serialization.serializer

class Request(
    val method: String,
    val target: Target,
    val headers: Headers,
    val remoteAddress: String,
    val minorVersion: Int,
    private val body: suspend () -> BodyContent,
) {
    /** The values of the `{name}` segments of the matched route. */
    var pathValues: Map<String, String> = emptyMap()
        internal set

    /** The signed-in user, set by `authenticate`. */
    var userId: Long? = null

    fun pathValue(name: String): String = pathValues[name] ?: ""

    fun query(name: String): String? = target.query(name)

    suspend fun readBody(): BodyContent = body()
}

/** What could be read of a request body, and why reading stopped before its end ([error], in Go's words), if it did. */
class BodyContent(val bytes: ByteArray, val error: String?)

/** Header fields in the order in which they came. */
class Headers(private val fields: List<Pair<String, String>>) {
    fun all(name: String): List<String> = fields.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

    operator fun get(name: String): String = fields.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second ?: ""

    /** Whether a comma-separated field contains the token. */
    fun hasToken(name: String, token: String): Boolean =
        all(name).any { value -> value.split(',').any { it.trim(' ', '\t').equals(token, ignoreCase = true) } }
}

/** A complete response. [status] null is 200 that no handler set; the access log shows it as 0. */
class Response(val status: Int?, val headers: List<Pair<String, String>> = emptyList(), val body: ByteArray = ByteArray(0)) {
    fun withHeader(name: String, value: String) = Response(status, headers + (name to value), body)
}

typealias Handler = suspend (Request) -> Response

inline fun <reified T> json(value: T, status: Int = 200): Response =
    Response(status, listOf("Content-Type" to "application/json"), encodeGoJson(serializer<T>(), value))

/** `http.Error`: a line of plain text. */
fun textError(message: String, status: Int, vararg headers: Pair<String, String>): Response =
    Response(status, listOf("Content-Type" to "text/plain; charset=utf-8", "X-Content-Type-Options" to "nosniff", *headers), "$message\n".encodeToByteArray())

fun statusText(status: Int): String = when (status) {
    200 -> "OK"
    201 -> "Created"
    204 -> "No Content"
    307 -> "Temporary Redirect"
    400 -> "Bad Request"
    401 -> "Unauthorized"
    403 -> "Forbidden"
    404 -> "Not Found"
    405 -> "Method Not Allowed"
    409 -> "Conflict"
    417 -> "Expectation Failed"
    422 -> "Unprocessable Entity"
    431 -> "Request Header Fields Too Large"
    500 -> "Internal Server Error"
    501 -> "Not Implemented"
    505 -> "HTTP Version Not Supported"
    else -> "status code $status"
}
