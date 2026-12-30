package conduit.json

import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json

/** The line that Go's `json.Encoder` writes: compact JSON with `<`, `>`, `&`, U+2028 and U+2029 escaped, and a newline. */
fun <T> encodeGoJson(serializer: SerializationStrategy<T>, value: T): ByteArray =
    (escapeHtml(Json.encodeToString(serializer, value)) + "\n").encodeToByteArray()

/** These characters occur only inside strings, so the finished text can be escaped. */
internal fun escapeHtml(json: String): String {
    if (json.none(::isEscaped)) return json
    return buildString(json.length + 64) {
        for (c in json) if (isEscaped(c)) append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
    }
}

private fun isEscaped(c: Char) = c == '<' || c == '>' || c == '&' || c == '\u2028' || c == '\u2029'
