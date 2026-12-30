package conduit.golang

import conduit.writeStdout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.format
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.datetime.offsetIn
import kotlin.time.Clock

/** JSON lines as the `slog.JSONHandler` writes them: time, level, message, then the attributes in their order. */
class Logger {
    private val zone = TimeZoneContext.System.currentTimeZone()
    private val turn = Mutex()

    suspend fun info(message: String, vararg attributes: Pair<String, Any>) = write("INFO", message, attributes)

    suspend fun error(message: String, vararg attributes: Pair<String, Any>) = write("ERROR", message, attributes)

    private suspend fun write(level: String, message: String, attributes: Array<out Pair<String, Any>>) {
        val now = Clock.System.now()
        val line = buildString {
            append("{\"time\":\"").append(now.format(DateTimeComponents.Formats.ISO_DATE_TIME_OFFSET, now.offsetIn(zone)))
            append("\",\"level\":\"").append(level).append("\",\"msg\":")
            appendLogString(message)
            for ((name, value) in attributes) {
                append(',')
                appendLogString(name)
                append(':')
                if (value is String) appendLogString(value) else append(value)
            }
            append("}\n")
        }.encodeToByteArray()
        turn.withLock { writeStdout(line) }
    }
}

/** A JSON string without HTML escapes; `slog` has short escapes only for `\n`, `\r` and `\t`. */
internal fun StringBuilder.appendLogString(text: String) {
    append('"')
    for (c in text) when {
        c == '"' || c == '\\' -> append('\\').append(c)
        c == '\n' -> append("\\n")
        c == '\r' -> append("\\r")
        c == '\t' -> append("\\t")
        c < ' ' || c == '\u2028' || c == '\u2029' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
        else -> append(c)
    }
    append('"')
}
