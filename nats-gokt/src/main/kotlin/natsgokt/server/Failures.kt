package natsgokt.server

import go.context.canceled
import go.errors.`as`
import go.errors.`is`
import go.io.eof
import go.io.errClosedPipe
import go.io.errUnexpectedEOF
import go.net.errClosed
import go.os.errDeadlineExceeded
import go.syscall.ECONNABORTED
import go.syscall.ECONNRESET
import go.syscall.EPIPE
import go.syscall.ETIMEDOUT
import go.syscall.Errno
import natsgokt.protocol.ProtocolException

/**
 * Whether [e] is an ordinary end of a connection: the client closed or reset it, it was closed here, a deadline (a drain,
 * a slow consumer) passed, or the client broke the protocol. A client can cause each of these at will, so none of them is
 * logged.
 */
internal fun isExpectedEnd(e: Exception): Boolean = when (e) {
    is ProtocolException -> true
    is GoError -> `is`(e, eof) || `is`(e, errUnexpectedEOF) || `is`(e, errClosedPipe) || `is`(e, errClosed) ||
        `is`(e, errDeadlineExceeded) || `is`(e, canceled) || isConnectionErrno(e)
    else -> false
}

/** Whether the system says that the connection to the peer is gone (a reset, a broken pipe, a network time-out). */
private fun isConnectionErrno(e: GoError): Boolean {
    var errno = Errno(0)
    if (!`as`(e, ptr(errno))) return false
    return errno == ECONNRESET || errno == EPIPE || errno == ECONNABORTED || errno == ETIMEDOUT
}

/** One line for a failure that ended a goroutine of [client]: type, message and the Kotlin line. */
internal fun Server.report(client: Client, e: Exception) {
    if (isExpectedEnd(e)) return
    val at = e.stackTraceToString().split('\n').firstOrNull { it.trim().startsWith("at ") }?.trim() ?: ""
    log("nats-gokt: client ${client.id} (${client.remote}) failed: $e $at".replace('\n', ' ').replace('\r', ' '))
}
