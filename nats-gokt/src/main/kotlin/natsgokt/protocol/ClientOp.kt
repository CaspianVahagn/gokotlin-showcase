package natsgokt.protocol

/**
 * One operation of the NATS client protocol, as the [Parser] reads it from a client.
 *
 * The byte fields are views of the parser's input (the read buffer, or the parser's own buffer for an op split over reads):
 * an op is valid until the next call of [Parser.next], as `bufio.Scanner.Bytes()` is in Go. The parser reuses one instance per
 * kind, so reading a stream of `PUB`s allocates nothing. Copy what you keep ([ByteArray.copyOf], [ByteArray.decodeToString]).
 */
sealed class ClientOp

/** `CONNECT <json>`. */
class Connect : ClientOp() {
    var json: ByteArray = NO_BYTES
        internal set
}

/** `PUB` and `HPUB`: a message for [subject], with an optional [reply] subject. */
sealed class Publish : ClientOp() {
    var subject: ByteArray = NO_BYTES
        internal set
    var reply: ByteArray? = null
        internal set

    /** The message as it goes on the wire: for `HPUB` the header block followed by the body. */
    var payload: ByteArray = NO_BYTES
        internal set
}

/** `PUB <subject> [reply] <size>`. */
class Pub : Publish()

/** `HPUB <subject> [reply] <header size> <total size>`: the first [headerSize] bytes of [payload] are the `NATS/1.0` header block. */
class HPub : Publish() {
    var headerSize: Int = 0
        internal set
}

/** `SUB <subject> [queue] <sid>`. */
class Sub : ClientOp() {
    var subject: ByteArray = NO_BYTES
        internal set
    var queue: ByteArray? = null
        internal set
    var sid: ByteArray = NO_BYTES
        internal set
}

/** `UNSUB <sid> [max]`; [max] is null when absent and for a value that is no number (nats-server then unsubscribes at once). */
class Unsub : ClientOp() {
    var sid: ByteArray = NO_BYTES
        internal set
    var max: Int? = null
        internal set
}

object Ping : ClientOp()

object Pong : ClientOp()

/** `+OK` or `INFO {..}` sent by a client: accepted and ignored, as nats-server does. */
object ClientOk : ClientOp()

/**
 * A protocol violation that ends the connection. [reply] is the text of the `-ERR '...'` that nats-server sends first, null when
 * it closes without one (an argument count it does not accept, for example).
 */
class ProtocolException(val reply: String?, message: String) : Exception(message)

val NO_BYTES = ByteArray(0)
