package natsgokt.protocol

import go.encoding.json.marshal
import go.encoding.json.unmarshal
import gokotlin.GoTag
import gokotlin.GoTagNaming
import gokotlin.GoTags

private val CRLF = "\r\n".encodeToByteArray()
private val MSG = "MSG ".encodeToByteArray()
private val HMSG = "HMSG ".encodeToByteArray()
private const val SP: Byte = 32

val OK_FRAME = "+OK\r\n".encodeToByteArray()
val PING_FRAME = "PING\r\n".encodeToByteArray()
val PONG_FRAME = "PONG\r\n".encodeToByteArray()

/** `MSG <subject> <sid> [reply] <size>\r\n<payload>\r\n`. */
fun ByteBuilder.appendMsg(subject: ByteArray, sid: ByteArray, reply: ByteArray?, payload: ByteArray) {
    append(MSG)
    appendHead(subject, sid, reply)
    appendDecimal(payload.size)
    append(CRLF)
    append(payload)
    append(CRLF)
}

/** `HMSG <subject> <sid> [reply] <header size> <total size>\r\n<headers><body>\r\n`; [payload] holds the headers and the body. */
fun ByteBuilder.appendHMsg(subject: ByteArray, sid: ByteArray, reply: ByteArray?, headerSize: Int, payload: ByteArray) {
    append(HMSG)
    appendHead(subject, sid, reply)
    appendDecimal(headerSize)
    append(SP)
    appendDecimal(payload.size)
    append(CRLF)
    append(payload)
    append(CRLF)
}

private fun ByteBuilder.appendHead(subject: ByteArray, sid: ByteArray, reply: ByteArray?) {
    append(subject)
    append(SP)
    append(sid)
    append(SP)
    if (reply != null) {
        append(reply)
        append(SP)
    }
}

/** The decimal digits of [n] (not negative), without a temporary string. */
fun ByteBuilder.appendDecimal(n: Int) {
    var scale = 1
    while (scale <= n / 10) scale *= 10
    var rest = n
    while (scale > 0) {
        append(('0'.code + rest / scale).toByte())
        rest %= scale
        scale /= 10
    }
}

/** `-ERR '<text>'\r\n`. */
fun ByteBuilder.appendErr(text: String) {
    append("-ERR '")
    append(text)
    append("'\r\n")
}

/** `INFO <json>\r\n`. */
fun ByteBuilder.appendInfo(info: ServerInfo) {
    append("INFO ")
    append(info.toJsonText())
    append(CRLF)
}

/** The `INFO` that a client gets on connect, in nats-server's field order (a subset: no clustering, no JetStream, no TLS). */
@GoTags("json", naming = GoTagNaming.SnakeCase)
class ServerInfo(
    var serverId: String = "",
    var serverName: String = "",
    var version: String = "",
    var proto: Int = 1,
    var go: String = "",
    var host: String = "",
    var port: Int = 0,
    var headers: Boolean = true,
    var maxPayload: Int = 0,
    @GoTag.Json(omitEmpty = true) var clientId: Long = 0,
    @GoTag.Json(omitEmpty = true) var clientIp: String = "",
    @GoTag.Json(omitEmpty = true) var authRequired: Boolean = false,
    @GoTag.Json(omitEmpty = true) var nonce: String = "",
    @GoTag.Json(omitEmpty = true) var connectInfo: Boolean = false,
    @GoTag.Json(omitEmpty = true) var ldm: Boolean = false,
) {
    fun toJsonText(): String = marshal(this).decodeToString()
}

/** The fields of `CONNECT` that the server reads; the defaults are nats-server's for a field the client leaves out. */
@GoTags("json", naming = GoTagNaming.SnakeCase)
class ConnectInfo(
    var verbose: Boolean = true,
    var pedantic: Boolean = true,
    var echo: Boolean = true,
    var headers: Boolean = false,
    var noResponders: Boolean = false,
    var protocol: Int = 0,
    var name: String = "",
    var lang: String = "",
    var version: String = "",
    var user: String = "",
    var pass: String = "",
    var authToken: String = "",
)

/** Decodes a `CONNECT` body; a body that is no JSON object is a protocol violation (nats-server closes without `-ERR`). */
fun parseConnectInfo(json: ByteArray): ConnectInfo {
    val info = ConnectInfo()
    try {
        unmarshal(json, info)
    } catch (e: GoError) {
        throw ProtocolException(null, "bad CONNECT: ${e.message}")
    }
    return info
}
