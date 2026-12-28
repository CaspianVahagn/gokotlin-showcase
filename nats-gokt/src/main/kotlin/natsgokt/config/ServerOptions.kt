package natsgokt.config

import go.time.Duration
import gokotlin.concurrent.milliseconds
import gokotlin.concurrent.minutes
import gokotlin.concurrent.seconds

/** The validated, immutable configuration of a server: what [serverOptions] builds and the server reads. */
data class ServerOptions(
    val host: String = "0.0.0.0",
    val port: Int = 4222,
    /** The monitoring port (`/varz`, `/connz`, ...); null: no monitoring endpoint. */
    val httpPort: Int? = null,
    val serverName: String = "",
    val limits: Limits = Limits(),
    val auth: AuthOptions = AuthOptions(),
    val store: StoreOptions? = null,
    /** Time a draining server gives its clients on SIGINT / SIGTERM before it closes them. */
    val drainTimeout: Duration = 10.seconds,
) {
    val address: String get() = "$host:$port"
}

/** Limits per connection and per server; the defaults are nats-server's. */
data class Limits(
    val maxPayload: ByteSize = 1.MiB,
    val maxControlLine: ByteSize = 4.KiB,
    val maxConnections: Int = 64 * 1024,
    /** Subscriptions per connection; 0: no limit. */
    val maxSubscriptions: Int = 0,
    val pingInterval: Duration = 2.minutes,
    val maxPingsOut: Int = 2,
    val authTimeout: Duration = 2.seconds,
    val writeDeadline: Duration = 10.seconds,
    /** Bytes waiting for a slow client before it is cut off ("Slow Consumer"). */
    val maxPending: ByteSize = 64.MiB,
    /** False: a producer waits a few milliseconds for a subscriber with more than 75 % of [maxPending] waiting (stall gate). */
    val noFastProducerStall: Boolean = false,
)

/** Users and tokens; empty means no authentication. */
data class AuthOptions(val users: List<UserAuth> = emptyList(), val tokens: List<TokenAuth> = emptyList()) {
    val required: Boolean get() = users.isNotEmpty() || tokens.isNotEmpty()
}

data class UserAuth(val user: String, val password: String, val permissions: Permissions = Permissions())

data class TokenAuth(val token: String, val permissions: Permissions = Permissions())

/** Publish and subscribe rules: a subject is allowed when [allow] is empty or matches it, and no [deny] matches it. */
data class Permissions(val publish: SubjectRules = SubjectRules(), val subscribe: SubjectRules = SubjectRules())

data class SubjectRules(val allow: List<String> = emptyList(), val deny: List<String> = emptyList())

/** The durable streams: a SQLite file and the streams declared in the configuration. */
data class StoreOptions(
    val path: String,
    val streams: List<StreamConfig> = emptyList(),
    /** Inserts of one writer transaction at most, and how long a message may wait for its transaction. */
    val batchSize: Int = 256,
    val batchDelay: Duration = 2.milliseconds,
)

data class StreamConfig(
    val name: String,
    val subjects: List<String>,
    /** 0: no limit. */
    val maxAge: Duration = Duration(0L),
    val maxMsgs: Long = 0,
    val maxBytes: ByteSize = ByteSize(0),
    val consumers: List<ConsumerConfig> = emptyList(),
)

data class ConsumerConfig(
    val name: String,
    /** A push consumer delivers to this subject; null: a pull consumer. */
    val deliverSubject: String? = null,
    val ackWait: Duration = 30.seconds,
    val maxDeliver: Int = 5,
    val maxInFlight: Int = 256,
    val start: StartPosition = StartPosition.All,
)

/** Where a new consumer starts: all messages, only new ones, from a sequence number or from a time (Unix nanoseconds). */
sealed interface StartPosition {
    data object All : StartPosition
    data object New : StartPosition
    data class AtSequence(val seq: Long) : StartPosition
    data class AtTime(val unixNanos: Long) : StartPosition
}

/** The configuration is wrong; [problems] lists every rule it breaks, one line each. */
class ConfigException(val problems: List<String>) : Exception(problems.joinToString("; "))
