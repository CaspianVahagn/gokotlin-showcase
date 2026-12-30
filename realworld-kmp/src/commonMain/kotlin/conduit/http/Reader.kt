package conduit.http

import conduit.golang.decodeGo
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

/** The request line and the header fields; [contentLength] is -1 for a chunked body. */
internal class Head(val method: String, val target: Target, val minorVersion: Int, val headers: Headers, val contentLength: Long) {
    /** An HTTP/1.0 client that asks to keep the connection. */
    val keepAlive10: Boolean get() = minorVersion == 0 && headers.hasToken("Connection", "keep-alive")
}

private const val MAX_HEAD = (1 shl 20) + 4096
private const val MAX_FIELDS = 500

/** Reads the lines of a request head and counts their bytes. */
private class Lines(private val input: Input, private val limit: Int) {
    private val line = Buffer()
    private var used = 0

    /** The next line without its end, or null at the end of the stream. */
    suspend fun next(): String? {
        while (input.fill()) {
            if (used++ == limit) throw BadRequest("431 Request Header Fields Too Large")
            val b = input.next()
            if (b == '\n'.code.toByte()) return text()
            line.writeByte(b)
        }
        return if (line.exhausted()) null else text()
    }

    private fun text() = line.readByteArray().decodeGo().removeSuffix("\r")
}

internal suspend fun readHead(input: Input, skipLineEnds: Boolean): Head {
    // some old clients send an extra line end behind the body of a POST
    var skipped = 0
    while (skipLineEnds && skipped++ < 4 && input.fill() && input.peek().toInt().toChar() in "\r\n") input.next()

    val lines = Lines(input, MAX_HEAD)
    val requestLine = lines.next() ?: throw ConnectionGone()
    val method = requestLine.substringBefore(' ')
    val targetAndVersion = requestLine.substringAfter(' ', "")
    val version = targetAndVersion.substringAfter(' ', "")
    if (method.isEmpty() || !method.all(::isTokenCharacter)) throw BadRequest()
    if (version.length != 8 || !version.startsWith("HTTP/") || version[5] !in '0'..'9' || version[6] != '.' || version[7] !in '0'..'9') throw BadRequest()
    val rawTarget = targetAndVersion.substringBefore(' ')
    val target = Target.parse(if (method == "CONNECT" && !rawTarget.startsWith('/')) "http://$rawTarget" else rawTarget) ?: throw BadRequest()
    val fields = readFields(lines)
    val headers = Headers(fields)

    val hosts = headers.all("Host")
    if (hosts.size > 1) throw BadRequest()
    val minor = version[7] - '0'
    val length = contentLength(headers, isChunked(headers, version[5] == '1' && minor > 0))
    if (version[5] != '1') throw BadRequest("505 HTTP Version Not Supported: unsupported protocol version")
    if (hosts.isEmpty() && minor > 0 && method != "CONNECT") throw BadRequest("400 Bad Request: missing required Host header")
    if (hosts.any { host -> !host.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "!$%&()*+,-.:;=[']_~" } }) {
        throw BadRequest("400 Bad Request: malformed Host header")
    }
    if (fields.any { ' ' in it.first }) throw BadRequest("400 Bad Request: invalid header name")
    return Head(method, target, minor, headers, length)
}

/** The fields up to the empty line. A line that starts with a space continues the one before it. */
private suspend fun readFields(lines: Lines): List<Pair<String, String>> {
    val joined = mutableListOf<String>()
    while (true) {
        val line = lines.next() ?: throw BadRequest()
        if (line.isEmpty()) break
        if (line[0] == ' ' || line[0] == '\t') {
            if (joined.isEmpty()) throw BadRequest()
            joined[joined.lastIndex] += " " + line.trim(' ', '\t')
        } else {
            if (':' !in line) throw BadRequest()
            joined += line.trim(' ', '\t')
        }
    }
    val fields = joined.map { line ->
        val name = line.substringBefore(':')
        val value = line.substringAfter(':')
        if (name.isEmpty() || !name.all { it == ' ' || isTokenCharacter(it) }) throw BadRequest()
        if (value.any { it < ' ' && it != '\t' || it == '\u007F' }) throw BadRequest()
        name to value.trimStart(' ', '\t')
    }
    if (fields.size > MAX_FIELDS) throw BadRequest("431 Request Header Fields Too Large")
    return fields
}

private fun isTokenCharacter(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "!#$%&'*+-.^_`|~"

/** Only one `Transfer-Encoding: chunked` is supported, to leave no room for request smuggling. HTTP/1.0 ignores the field. */
private fun isChunked(headers: Headers, supported: Boolean): Boolean {
    val encodings = headers.all("Transfer-Encoding")
    if (encodings.isEmpty() || !supported) return false
    if (encodings.size > 1 || !encodings[0].equals("chunked", ignoreCase = true)) throw BadRequest("501 Not Implemented", "Unsupported transfer encoding")
    return true
}

private fun contentLength(headers: Headers, chunked: Boolean): Long {
    val lengths = headers.all("Content-Length").map { it.trim(' ', '\t') }.distinct()
    if (lengths.size > 1) throw BadRequest()
    val length = lengths.firstOrNull()?.let { text ->
        if (text.isEmpty() || !text.all { it in '0'..'9' }) throw BadRequest()
        text.toLongOrNull() ?: throw BadRequest()
    }
    return if (chunked) -1 else length ?: 0
}

/** The body of a request, read when the handler asks for it. */
internal class Body(private val input: Input, private val head: Head, private val output: ByteWriteChannel) {
    val expectsContinue: Boolean = head.headers.hasToken("Expect", "100-continue")

    /** Whether the client waits for `100 Continue` before it sends the body. */
    private val waits = expectsContinue && head.minorVersion > 0 && head.contentLength != 0L
    private var started = false

    /** Whether the input stands behind the body. */
    var isRead: Boolean = head.contentLength == 0L
        private set

    suspend fun read(): BodyContent {
        if (isRead || started) return BodyContent(ByteArray(0), null)
        started = true
        if (waits) {
            output.writeFully("HTTP/1.1 100 Continue\r\n\r\n".encodeToByteArray())
            output.flush()
        }
        val sink = Buffer()
        val error = try {
            transfer(sink, Long.MAX_VALUE)
            null
        } catch (e: BodyException) {
            e.message
        }
        return BodyContent(sink.readByteArray(), error)
    }

    /** Skips a body that the handler did not read, up to 256 KB. False when the connection cannot be used for another request. */
    suspend fun discard(): Boolean {
        if (isRead) return true
        if (started || waits || head.contentLength > MAX_DISCARD) return false
        started = true
        try {
            transfer(null, MAX_DISCARD)
        } catch (_: BodyException) {
        }
        return isRead
    }

    private suspend fun transfer(sink: Buffer?, limit: Long) {
        if (head.contentLength > 0) {
            copy(head.contentLength.toULong(), sink)
            isRead = true
            return
        }
        var total = 0uL
        var excess = 0L
        while (true) {
            val line = chunkLine()
            val size = chunkSize(line.substringBefore(';').trimEnd(' ', '\t'))
            // little data with long extensions is an attack
            excess = maxOf(0, excess + line.length + 2 - 16 - 2 * minOf(size, 1uL shl 40).toLong())
            if (excess > 16 * 1024) throw BodyException("chunked encoding contains too much non-data")
            if (size == 0uL) break
            total += size
            if (total > limit.toULong()) return
            copy(size, sink)
            if (nextByte() != '\r'.code.toByte() || nextByte() != '\n'.code.toByte()) throw BodyException("malformed chunked encoding")
        }
        // trailer fields are read and ignored
        try {
            readFields(Lines(input, 4096))
        } catch (_: BadRequest) {
            throw BodyException("http: unexpected EOF reading trailer")
        }
        isRead = true
    }

    private suspend fun copy(size: ULong, sink: Buffer?) {
        var rest = size
        while (rest > 0uL) {
            if (!input.fill()) throw BodyException("unexpected EOF")
            rest -= input.take(minOf(rest, Long.MAX_VALUE.toULong()).toLong(), sink).toULong()
        }
    }

    private suspend fun nextByte(): Byte = if (input.fill()) input.next() else throw BodyException("unexpected EOF")

    private suspend fun chunkLine(): String {
        val line = StringBuilder()
        while (true) {
            val c = (nextByte().toInt() and 0xFF).toChar()
            if (c == '\n') break
            line.append(c)
            if (line.length == 4096) throw BodyException("header line too long")
        }
        return when (line.indexOf('\r')) {
            -1 -> throw BodyException("chunked line ends with bare LF")
            line.length - 1 -> line.substring(0, line.length - 1)
            else -> throw BodyException("invalid CR in chunked line")
        }
    }

    private fun chunkSize(digits: String): ULong {
        if (digits.isEmpty()) throw BodyException("empty hex number for chunk length")
        digits.forEachIndexed { i, c ->
            if (c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F') throw BodyException("invalid byte in chunk length")
            if (i == 16) throw BodyException("http chunk length too large")
        }
        return digits.toULong(16)
    }

    private companion object {
        const val MAX_DISCARD = 256L shl 10
    }
}

/** A body that ends too early or is not valid, in Go's words. */
private class BodyException(message: String) : Exception(message)
