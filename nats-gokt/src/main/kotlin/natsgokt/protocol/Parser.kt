package natsgokt.protocol

import go.encoding.json.valid

private const val CR: Byte = 13
private const val LF: Byte = 10
private const val SPACE: Byte = 32
private const val TAB: Byte = 9

/** nats-server's limit for the `CONNECT` line, which may carry credentials (MAX_CONNECT_LINE_SIZE). */
const val MAX_CONNECT_LINE = 64 * 1024

/** The most arguments any op takes (`HPUB subject reply hdr total`); one more is "too many". */
private const val MAX_ARGS = 4

private val OP_PUB = "PUB".encodeToByteArray()
private val OP_HPUB = "HPUB".encodeToByteArray()
private val OP_SUB = "SUB".encodeToByteArray()
private val OP_UNSUB = "UNSUB".encodeToByteArray()
private val OP_PING = "PING".encodeToByteArray()
private val OP_PONG = "PONG".encodeToByteArray()
private val OP_CONNECT = "CONNECT".encodeToByteArray()
private val OP_INFO = "INFO".encodeToByteArray()
private val OP_OK = "+OK".encodeToByteArray()
private val OP_ERR = "-ERR".encodeToByteArray()

const val UNKNOWN_OPERATION = "Unknown Protocol Operation"
const val MAX_PAYLOAD_VIOLATION = "Maximum Payload Violation"
const val MAX_CONTROL_LINE_EXCEEDED = "maximum control line exceeded"
const val AUTHORIZATION_VIOLATION = "Authorization Violation"

/**
 * The client side of the NATS protocol as a streaming parser: [feed] it each buffer that `read` filled, then take ops with
 * [next] until it returns null. An op, its control line or its payload may be split over any number of reads; the parser keeps
 * the part it has in its own buffers. When a whole op is in the read buffer (the usual case) nothing is copied: the fields of
 * the op are views of the buffer.
 *
 * Rules as nats-server: op names are case insensitive, arguments are separated by spaces or tabs, a control line ends with
 * `\n` (a `\r` before it is dropped), a payload is read by its byte count and must be followed by `\r\n`.
 */
class Parser(private val maxControlLine: Int = 4096, private val maxPayload: Int = 1024 * 1024) {
    private val pub = Pub()
    private val hpub = HPub()
    private val sub = Sub()
    private val unsub = Unsub()
    private val connect = Connect()

    private var buf = NO_BYTES
    private var pos = 0
    private var end = 0

    /** A control line split over reads, or the line of an op whose payload is split; its ops point into it. */
    private val line = ByteBuilder(256)
    private var partialLine = false

    /** True while the current line is in [line] rather than a view of the read buffer. */
    private var lineCopied = false

    /** The control line the [args] refer to, set by [splitArgs]. */
    private var currentLine = NO_BYTES

    /** While the client still has to authenticate, a line that does not begin like `CONNECT` is refused at its first byte. */
    var expectConnect = false

    /** Whether `HPUB` is accepted: a client that did not ask for headers in `CONNECT` is cut off at the control line. */
    var acceptsHeaders = true

    /** A payload split over reads. */
    private val payload = ByteBuilder(1024)
    private var awaiting: Publish? = null
    private var payloadSize = 0
    private var missing = 0

    /** Start and end of each argument of the current control line, in pairs. */
    private val args = IntArray(2 * (MAX_ARGS + 1))
    private var argCount = 0

    /** The next input: the first [n] bytes of [data]. The ops of the previous input must have been handled. */
    fun feed(data: ByteArray, n: Int = data.size) {
        buf = data
        pos = 0
        end = n
    }

    /** The next complete op of the input, or null when the input is used up (feed the next read then). */
    fun next(): ClientOp? {
        awaiting?.let { return continuePayload(it) }
        if (!partialLine) {
            line.clear()
            if (expectConnect && pos < end && buf[pos] != 'C'.code.toByte() && buf[pos] != 'c'.code.toByte()) {
                throw ProtocolException(AUTHORIZATION_VIOLATION, "op before CONNECT")
            }
        }
        val newline = buf.view(pos, end).indexOf(LF)
        if (newline < 0) {
            line.append(buf, pos, end)
            pos = end
            partialLine = true
            if (line.length > limitFor(line.bytes())) throw ProtocolException(MAX_CONTROL_LINE_EXCEEDED, "control line of ${line.length} bytes")
            return null
        }
        val lineEnd = pos + newline
        val text = if (partialLine) {
            line.append(buf, pos, lineEnd)
            line.bytes()
        } else {
            buf.view(pos, lineEnd)
        }
        lineCopied = partialLine
        partialLine = false
        pos = lineEnd + 1
        return parseLine(text, if (text.isNotEmpty() && text[text.size - 1] == CR) text.size - 1 else text.size)
    }

    private fun limitFor(text: ByteArray): Int =
        if (text.isNotEmpty() && (text[0] == 'C'.code.toByte() || text[0] == 'c'.code.toByte())) maxOf(maxControlLine, MAX_CONNECT_LINE) else maxControlLine

    private fun parseLine(text: ByteArray, size: Int): ClientOp? {
        var opEnd = 0
        while (opEnd < size && !text[opEnd].isBlank()) opEnd++
        val name = text.view(0, opEnd)
        val hasArgs = opEnd < size
        if (size - opEnd > limitFor(text)) throw ProtocolException(MAX_CONTROL_LINE_EXCEEDED, "control line of $size bytes")
        return when {
            name.isOp(OP_PUB) -> parsePub(text, opEnd, size, hasArgs)
            name.isOp(OP_HPUB) -> parseHPub(text, opEnd, size, hasArgs)
            name.isOp(OP_SUB) -> parseSub(text, opEnd, size, hasArgs)
            name.isOp(OP_UNSUB) -> parseUnsub(text, opEnd, size, hasArgs)
            name.isOp(OP_PING) -> Ping
            name.isOp(OP_PONG) -> Pong
            name.isOp(OP_CONNECT) -> parseConnect(text, opEnd, size)
            name.isOp(OP_OK) -> ClientOk
            name.isOp(OP_INFO) -> parseInfo(text, opEnd, size)
            name.isOp(OP_ERR) -> throw ProtocolException(null, "${name.decodeToString()} from a client")
            else -> parseGlued(text, size) ?: throw ProtocolException(UNKNOWN_OPERATION, "unknown op '${name.decodeToString()}'")
        }
    }

    /**
     * A line whose first word only begins like an op name. nats-server takes what follows `CONNECT` or `INFO` as the
     * argument without asking for a blank, and ignores all that follows `PING`, `PONG` and `+OK`. The other ops want the
     * blank, so for them this returns null.
     */
    private fun parseGlued(text: ByteArray, size: Int): ClientOp? {
        val line = text.view(0, size)
        return when {
            line.startsWithOp(OP_PING) -> Ping
            line.startsWithOp(OP_PONG) -> Pong
            line.startsWithOp(OP_OK) -> ClientOk
            line.startsWithOp(OP_CONNECT) -> {
                checkArgumentLength(text, size - OP_CONNECT.size)
                parseConnect(text, OP_CONNECT.size, size)
            }
            line.startsWithOp(OP_INFO) -> {
                checkArgumentLength(text, size - OP_INFO.size)
                parseInfo(text, OP_INFO.size, size)
            }
            else -> null
        }
    }

    private fun checkArgumentLength(text: ByteArray, length: Int) {
        if (length > limitFor(text)) throw ProtocolException(MAX_CONTROL_LINE_EXCEEDED, "argument of $length bytes")
    }

    private fun parsePub(text: ByteArray, from: Int, size: Int, hasArgs: Boolean): ClientOp? {
        requireArgs(hasArgs, "PUB")
        splitArgs(text, from, size)
        if (argCount != 2 && argCount != 3) throw ProtocolException(null, "PUB with $argCount arguments")
        val n = argSize(argCount - 1)
        if (n < 0) throw ProtocolException(null, "PUB with a bad size")
        checkPayload(n)
        bind(pub, text)
        return startPayload(pub, n)
    }

    private fun parseHPub(text: ByteArray, from: Int, size: Int, hasArgs: Boolean): ClientOp? {
        requireArgs(hasArgs, "HPUB")
        if (!acceptsHeaders) throw ProtocolException(null, "HPUB without headers support")
        splitArgs(text, from, size)
        if (argCount != 3 && argCount != 4) throw ProtocolException(null, "HPUB with $argCount arguments")
        val headers = argSize(argCount - 2)
        val total = argSize(argCount - 1)
        if (headers < 0 || total < 0 || headers > total) throw ProtocolException(null, "HPUB with bad sizes")
        checkPayload(total)
        hpub.headerSize = headers
        bind(hpub, text)
        return startPayload(hpub, total)
    }

    private fun parseSub(text: ByteArray, from: Int, size: Int, hasArgs: Boolean): ClientOp {
        requireArgs(hasArgs, "SUB")
        splitArgs(text, from, size)
        if (argCount != 2 && argCount != 3) throw ProtocolException(null, "SUB with $argCount arguments")
        sub.subject = arg(text, 0)
        sub.queue = if (argCount == 3) arg(text, 1) else null
        sub.sid = arg(text, argCount - 1)
        return sub
    }

    private fun parseUnsub(text: ByteArray, from: Int, size: Int, hasArgs: Boolean): ClientOp {
        requireArgs(hasArgs, "UNSUB")
        splitArgs(text, from, size)
        if (argCount != 1 && argCount != 2) throw ProtocolException(null, "UNSUB with $argCount arguments")
        unsub.sid = arg(text, 0)
        unsub.max = if (argCount == 2) argSize(1).takeIf { it >= 0 } else null
        return unsub
    }

    /** Without an argument the JSON is empty, and the client is closed without an `-ERR`, as by nats-server. */
    private fun parseConnect(text: ByteArray, from: Int, size: Int): ClientOp {
        connect.json = argumentText(text, from, size)
        return connect
    }

    /** nats-server reads the `INFO` of a client as a JSON object and ignores it; anything else closes the connection. */
    private fun parseInfo(text: ByteArray, from: Int, size: Int): ClientOp {
        val json = argumentText(text, from, size)
        if (!valid(json) || json[0] != '{'.code.toByte()) throw ProtocolException(null, "bad INFO from a client")
        return ClientOk
    }

    /** The rest of the control line after the op name and its blanks. */
    private fun argumentText(text: ByteArray, from: Int, size: Int): ByteArray {
        var start = from
        while (start < size && text[start].isBlank()) start++
        return text.view(start, size)
    }

    /** nats-server wants a space or tab after the name of an op with arguments; without one it is an unknown op. */
    private fun requireArgs(hasArgs: Boolean, op: String) {
        if (!hasArgs) throw ProtocolException(UNKNOWN_OPERATION, "$op without arguments")
    }

    private fun checkPayload(n: Int) {
        if (n > maxPayload) throw ProtocolException(MAX_PAYLOAD_VIOLATION, "payload of $n bytes, max $maxPayload")
    }

    /** Points the subject and reply of [op] at the arguments of the current line in [text]. */
    private fun bind(op: Publish, text: ByteArray) {
        val withReply = if (op is HPub) argCount == 4 else argCount == 3
        op.subject = arg(text, 0)
        op.reply = if (withReply) arg(text, 1) else null
    }

    /** The payload of [op] follows the line: take it from the buffer when it is all there, else start collecting it. */
    private fun startPayload(op: Publish, n: Int): ClientOp? {
        if (end - pos >= n + 2) {
            checkPayloadEnd(buf, pos + n)
            op.payload = buf.view(pos, pos + n)
            pos += n + 2
            return op
        }
        if (!lineCopied) {
            // the line is a view of the read buffer, which the next read overwrites: copy it and point the op into the copy
            line.clear()
            line.append(currentLine)
            currentLine = line.bytes()
            lineCopied = true
            bind(op, currentLine)
        }
        payload.clear()
        payload.append(buf, pos, end)
        payloadSize = n
        missing = n + 2 - (end - pos)
        pos = end
        awaiting = op
        return null
    }

    private fun continuePayload(op: Publish): ClientOp? {
        val take = minOf(missing, end - pos)
        payload.append(buf, pos, pos + take)
        pos += take
        missing -= take
        if (missing > 0) return null
        val bytes = payload.bytes()
        checkPayloadEnd(bytes, payloadSize)
        op.payload = bytes.view(0, payloadSize)
        awaiting = null
        return op
    }

    private fun checkPayloadEnd(bytes: ByteArray, at: Int) {
        if (bytes[at] != CR || bytes[at + 1] != LF) throw ProtocolException(UNKNOWN_OPERATION, "payload not followed by CRLF")
    }

    private fun splitArgs(text: ByteArray, from: Int, size: Int) {
        currentLine = text
        argCount = 0
        var i = from
        while (i < size) {
            while (i < size && text[i].isBlank()) i++
            if (i == size) break
            val start = i
            while (i < size && !text[i].isBlank()) i++
            if (argCount == MAX_ARGS + 1) {
                argCount++
                return
            }
            args[2 * argCount] = start
            args[2 * argCount + 1] = i
            argCount++
        }
    }

    private fun arg(text: ByteArray, i: Int): ByteArray = text.view(args[2 * i], args[2 * i + 1])

    /** The decimal argument [i] as nats-server's `parseSize`: -1 for anything but digits, and on overflow. */
    private fun argSize(i: Int): Int {
        val start = args[2 * i]
        val stop = args[2 * i + 1]
        if (stop - start > 18) return -1
        var n = 0
        for (k in start until stop) {
            val d = currentLine[k] - '0'.code.toByte()
            if (d < 0 || d > 9) return -1
            n = n * 10 + d
        }
        return n
    }
}

private fun Byte.isBlank(): Boolean = this == SPACE || this == TAB

private fun ByteArray.startsWithOp(upper: ByteArray): Boolean = size >= upper.size && view(0, upper.size).isOp(upper)

/** Case-insensitive comparison of an op name with its upper case spelling. */
private fun ByteArray.isOp(upper: ByteArray): Boolean {
    if (size != upper.size) return false
    for (i in indices) {
        val b = this[i]
        val u = if (b >= 'a'.code.toByte() && b <= 'z'.code.toByte()) (b - 32).toByte() else b
        if (u != upper[i]) return false
    }
    return true
}
