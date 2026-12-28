package natsgokt.stream

import go.encoding.json.marshal
import go.encoding.json.unmarshal
import go.time.Duration
import gokotlin.GoTag
import gokotlin.GoTagNaming
import gokotlin.GoTags
import natsgokt.config.ByteSize
import natsgokt.config.ConsumerConfig
import natsgokt.config.StartPosition
import natsgokt.config.StreamConfig

const val API_PREFIX = "\$GS."
const val ACK_PREFIX = "\$GS.ACK."

// The JSON of the `$GS.*` API (README "Streams"); durations are nanoseconds, as Go's time.Duration marshals.

@GoTags("json", naming = GoTagNaming.SnakeCase)
class StreamRequest(
    var subjects: List<String> = emptyList(),
    var maxAge: Long = 0,
    var maxMsgs: Long = 0,
    var maxBytes: Long = 0,
) {
    fun toConfig(name: String) = StreamConfig(name, subjects, Duration(maxAge), maxMsgs, ByteSize(maxBytes))
}

fun StreamConfig.toRequest() = StreamRequest(subjects, maxAge.toLong(), maxMsgs, maxBytes.bytes)

@GoTags("json", naming = GoTagNaming.SnakeCase)
class ConsumerRequest(
    var deliverSubject: String = "",
    var ackWait: Long = 0,
    var maxDeliver: Int = 0,
    var maxInFlight: Int = 0,
    /** `all`, `new`, `seq:<n>` or `time:<unix nanos>`. */
    var start: String = "all",
) {
    /** The config, with the defaults of [ConsumerConfig] for what the request leaves at 0. */
    fun toConfig(name: String): ConsumerConfig {
        val defaults = ConsumerConfig(name)
        return ConsumerConfig(
            name = name,
            deliverSubject = deliverSubject.ifEmpty { null },
            ackWait = if (ackWait > 0) Duration(ackWait) else defaults.ackWait,
            maxDeliver = if (maxDeliver > 0) maxDeliver else defaults.maxDeliver,
            maxInFlight = if (maxInFlight > 0) maxInFlight else defaults.maxInFlight,
            start = parseStart(start),
        )
    }
}

fun ConsumerConfig.toRequest() = ConsumerRequest(deliverSubject ?: "", ackWait.toLong(), maxDeliver, maxInFlight, start.text())

fun StartPosition.text(): String = when (this) {
    StartPosition.All -> "all"
    StartPosition.New -> "new"
    is StartPosition.AtSequence -> "seq:$seq"
    is StartPosition.AtTime -> "time:$unixNanos"
}

/** The inverse of [text]; a wrong text is an [ApiException]. */
fun parseStart(text: String): StartPosition = when {
    text == "" || text == "all" -> StartPosition.All
    text == "new" -> StartPosition.New
    text.startsWith("seq:") -> StartPosition.AtSequence(text.removePrefix("seq:").toLongOrNull() ?: throw ApiException("bad start '$text'"))
    text.startsWith("time:") -> StartPosition.AtTime(text.removePrefix("time:").toLongOrNull() ?: throw ApiException("bad start '$text'"))
    else -> throw ApiException("bad start '$text' (all, new, seq:<n>, time:<unix nanos>)")
}

@GoTags("json", naming = GoTagNaming.SnakeCase)
class StreamInfo(
    var name: String = "",
    var subjects: List<String> = emptyList(),
    var maxAge: Long = 0,
    var maxMsgs: Long = 0,
    var maxBytes: Long = 0,
    var messages: Long = 0,
    var bytes: Long = 0,
    var firstSeq: Long = 0,
    var lastSeq: Long = 0,
    var consumers: List<String> = emptyList(),
)

@GoTags("json", naming = GoTagNaming.SnakeCase)
class ConsumerInfo(
    var stream: String = "",
    var name: String = "",
    @GoTag.Json(omitEmpty = true) var deliverSubject: String = "",
    var ackWait: Long = 0,
    var maxDeliver: Int = 0,
    var maxInFlight: Int = 0,
    var start: String = "",
    var nextSeq: Long = 0,
    var ackFloor: Long = 0,
    var inFlight: Int = 0,
)

@GoTags("json", naming = GoTagNaming.SnakeCase)
class NextRequest(var batch: Int = 1)

@GoTags("json")
class PubAck(var stream: String = "", var seq: Long = 0)

@GoTags("json")
class ApiError(var error: String = "")

@GoTags("json")
class Deleted(var deleted: Boolean = true)

/** A request the API refuses; the reply is `{"error": message}`. */
class ApiException(message: String) : Exception(message)

fun toJson(value: Any): ByteArray = marshal(value)

/** [body] into [target]; empty means the defaults, bad JSON an [ApiException]. */
fun <T : Any> parseJson(body: ByteArray, target: T): T {
    if (body.isEmpty()) return target
    try {
        unmarshal(body, target)
    } catch (e: GoError) {
        throw ApiException("bad JSON: ${e.message}")
    }
    return target
}
