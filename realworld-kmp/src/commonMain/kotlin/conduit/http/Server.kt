package conduit.http

import conduit.ioDispatcher
import conduit.maxConnections
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format
import kotlinx.datetime.format.DayOfWeekNames
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.format.char
import kotlinx.datetime.toLocalDateTime
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * An HTTP/1.1 server on the sockets of ktor-network that treats odd requests as Go's `net/http` does. Every connection is a
 * coroutine that reads a request, runs the [handler] and writes the response, until one side closes.
 */
class Server(private val handler: Handler) {
    private val selector = SelectorManager(ioDispatcher)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val turn = Mutex()
    private val connections = mutableSetOf<Connection>()
    private val free = Semaphore(maxConnections)
    @Volatile private var closing = false
    private var listener: ServerSocket? = null

    /** Binds the port on all addresses and accepts connections until [shutdown]; throws an exception with Go's text when it cannot. */
    suspend fun listen(port: ULong) {
        if (port > 65535uL) throw Exception("listen tcp: address $port: invalid port")
        val socket = try {
            bind("::", port.toInt()) // IPv4 too
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = generateSequence<Throwable>(e) { it.cause }.map { it.message ?: "" }.firstOrNull { it.isNotEmpty() } ?: "failed"
            if ("already in use" in reason.lowercase()) throw Exception("listen tcp :$port: bind: address already in use")
            // a machine without IPv6
            try {
                bind("0.0.0.0", port.toInt())
            } catch (_: Exception) {
                throw Exception("listen tcp :$port: bind: ${reason.lowercase()}")
            }
        }
        listener = socket
        scope.launch {
            while (true) {
                free.acquire()
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    free.release()
                    if (socket.socketContext.isCompleted || closing) break
                    delay(10.milliseconds) // out of file descriptors, or the client is gone again
                    continue
                }
                val connection = try {
                    Connection(client, handler) { closing }
                } catch (e: Exception) { // the client is gone before its address could be read
                    client.close()
                    free.release()
                    continue
                }
                turn.withLock {
                    if (closing) client.close() else {
                        connections += connection
                        connection.job = scope.launch {
                            try {
                                connection.serve()
                            } finally {
                                withContext(NonCancellable) { turn.withLock { connections -= connection } }
                                free.release()
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun bind(host: String, port: Int) =
        aSocket(selector).tcp().bind(InetSocketAddress(host, port)) { reuseAddress = true }

    /** Stops accepting, closes idle connections and waits for the running requests, at most [grace]. */
    suspend fun shutdown(grace: Duration) {
        val busy = turn.withLock {
            closing = true
            listener?.close()
            val (active, idle) = connections.partition { it.active }
            idle.forEach { it.close() }
            active.mapNotNull { it.job }
        }
        val finished = withTimeoutOrNull(grace) { busy.joinAll(); true }
        scope.cancel()
        selector.close()
        if (finished == null) throw Exception("context deadline exceeded")
    }
}

/** A request that is answered without a handler, by [status] alone, and ends the connection. */
internal class BadRequest(val status: String = "400 Bad Request", val text: String = status) : Exception(status)

/** The connection ended, or nothing came in time: there is nobody to answer. */
internal class ConnectionGone : Exception()

private class Connection(private val socket: Socket, private val handler: Handler, private val closing: () -> Boolean) {
    var job: Job? = null

    /** True from the first byte of a request to the last one of its response. */
    @Volatile var active = false
        private set

    private val input = Input(socket.openReadChannel())
    private val output: ByteWriteChannel = socket.openWriteChannel()
    private val remoteAddress = (socket.remoteAddress as InetSocketAddress).let { formatAddress(it.resolveAddress(), it.port) }

    fun close() {
        job?.cancel()
        socket.close()
    }

    /** Serves requests until the connection ends. An exception must not leave it: Kotlin/Native would end the program. */
    suspend fun serve() {
        try {
            try {
                serveRequests()
            } catch (e: BadRequest) {
                val message = "HTTP/1.1 ${e.status}\r\nContent-Type: text/plain; charset=utf-8\r\nConnection: close\r\n\r\n${e.text}"
                output.writeFully(message.encodeToByteArray())
                finish(unread = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // the client closed or reset the connection while something was read or written
        } finally {
            socket.close()
        }
    }

    private suspend fun serveRequests() {
        var previousMethod = ""
        do {
            // the time limit starts with the connection, later with the first byte of a request
            if (previousMethod.isNotEmpty() && !input.fill()) return
            val head = withTimeoutOrNull(HEADER_TIMEOUT) {
                if (!input.fill()) throw ConnectionGone()
                active = true
                readHead(input, skipLineEnds = previousMethod == "POST")
            } ?: return
            previousMethod = head.method
            val keep = answer(head)
            active = false
        } while (keep && !closing())
    }

    /** Ends the output; with [unread] input reads on for a moment, as closing would reset the connection and could lose the response. */
    private suspend fun finish(unread: Boolean) {
        output.flushAndClose()
        if (unread) withTimeoutOrNull(500.milliseconds) { while (input.fill()) input.discardBuffered() }
    }

    /** Runs the handler and writes its response. False when the connection is to be closed. */
    private suspend fun answer(head: Head): Boolean {
        val body = Body(input, head, output)
        val request = Request(head.method, head.target, head.headers, remoteAddress, head.minorVersion, body::read)
        val expect = head.headers["Expect"]
        val response = when {
            expect.isNotEmpty() && !body.expectsContinue -> Response(417, listOf("Connection" to "close"))
            head.method == "OPTIONS" && head.target.path == "*" -> Response(200)
            else -> handler(request)
        }

        val isHead = head.method == "HEAD"
        val status = response.status ?: 200
        val hasBody = status >= 200 && status != 204 && status != 304
        // Go buffers 2048 bytes: a response that fits has a Content-Length, a longer one is sent in chunks
        val hasLength = hasBody && response.body.size <= 2048 && !(isHead && response.body.isEmpty())
        val keepsOld = head.keepAlive10 && (isHead || hasLength || !hasBody)
        val chunked = hasBody && !isHead && !hasLength && head.minorVersion > 0
        val saysClose = response.headers.any { it.first == "Connection" && it.second == "close" }
        val wantsClose = saysClose || closing() || head.method == "CONNECT"
        var close = wantsClose || !keepsOld && (head.minorVersion == 0 || head.headers.hasToken("Connection", "close"))
        // the next request starts behind the body of this one
        if (!close) close = !body.discard()

        val headers = buildString {
            append(if (head.minorVersion > 0) "HTTP/1.1 " else "HTTP/1.0 ").append(status).append(' ').append(statusText(status)).append("\r\n")
            for ((name, value) in response.headers) if (name != "Connection") append(name).append(": ").append(value).append("\r\n")
            append("Date: ").append(Clock.System.now().toLocalDateTime(TimeZone.UTC).format(httpDate)).append("\r\n")
            if (hasLength) append("Content-Length: ").append(response.body.size).append("\r\n")
            if (chunked) append("Transfer-Encoding: chunked\r\n")
            if (saysClose || close && head.minorVersion > 0) append("Connection: close\r\n") else if (!close && keepsOld) append("Connection: keep-alive\r\n")
            append("\r\n")
            if (chunked) append(response.body.size.toString(16)).append("\r\n")
        }
        output.writeFully(headers.encodeToByteArray())
        if (hasBody && !isHead) output.writeFully(response.body)
        if (chunked) output.writeFully("\r\n0\r\n\r\n".encodeToByteArray())
        if (close) finish(unread = !body.isRead) else output.flush()
        return !close
    }

    private companion object {
        val HEADER_TIMEOUT = 10.seconds
    }
}

/** The bytes of a connection, read through a small buffer. */
internal class Input(private val channel: ByteReadChannel) {
    private val buffer = ByteArray(4096)
    private var pos = 0
    private var end = 0

    /** Waits for input. False at the end of the stream. */
    suspend fun fill(): Boolean {
        while (pos == end) {
            val n = channel.readAvailable(buffer, 0, buffer.size)
            if (n < 0) return false
            pos = 0
            end = n
        }
        return true
    }

    fun discardBuffered() { pos = end }

    /** The next byte without taking it; [fill] must have returned true. */
    fun peek(): Byte = buffer[pos]

    fun next(): Byte = buffer[pos++]

    /** Moves up to [limit] buffered bytes to [sink]. */
    fun take(limit: Long, sink: kotlinx.io.Buffer?): Int {
        val n = minOf(limit, (end - pos).toLong()).toInt()
        sink?.write(buffer, pos, pos + n)
        pos += n
        return n
    }
}

private val httpDate = LocalDateTime.Format {
    dayOfWeek(DayOfWeekNames.ENGLISH_ABBREVIATED); chars(", "); day(); char(' '); monthName(MonthNames.ENGLISH_ABBREVIATED); char(' '); year()
    char(' '); hour(); char(':'); minute(); char(':'); second(); chars(" GMT")
}

/** `127.0.0.1:4711` or `[::1]:4711`; an IPv4 address that arrives on the IPv6 socket is shown as IPv4. */
internal fun formatAddress(address: ByteArray?, port: Int): String {
    if (address == null) return ":$port"
    val bytes = address.map { it.toInt() and 0xFF }
    val mapped = bytes.size == 16 && bytes.take(10).all { it == 0 } && bytes[10] == 0xFF && bytes[11] == 0xFF
    if (bytes.size == 4 || mapped) return bytes.takeLast(4).joinToString(".") + ":$port"
    val groups = bytes.chunked(2) { (high, low) -> high * 256 + low }
    // the longest run of zeros, the first one of equal length, becomes ::
    var start = 0
    var length = 0
    for (i in groups.indices) {
        val run = groups.drop(i).takeWhile { it == 0 }.size
        if (run > length) { start = i; length = run }
    }
    val text = if (length < 2) groups.joinToString(":") { it.toString(16) }
    else groups.take(start).joinToString(":") { it.toString(16) } + "::" + groups.drop(start + length).joinToString(":") { it.toString(16) }
    return "[$text]:$port"
}
