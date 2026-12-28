package natsgokt.config

import go.flag.ContinueOnError
import go.flag.newFlagSet
import go.os.getenv
import go.time.Duration
import natsgokt.subject.Subject

@DslMarker
annotation class NatsDsl

/**
 * The configuration of a server as Kotlin code, checked when it is built:
 *
 * ```kotlin
 * val options = serverOptions {
 *     listen("0.0.0.0", 4222)
 *     limits { maxPayload = 1.MiB; pingInterval = 2.minutes }
 *     auth { user("alice", password = env("ALICE_PW")) { publish { allow("orders.>") } } }
 * }
 * ```
 *
 * Every rule that the configuration breaks is listed in one [ConfigException].
 */
inline fun serverOptions(block: ServerOptionsBuilder.() -> Unit): ServerOptions = ServerOptionsBuilder().apply(block).build()

/** An environment variable, or "" when it is not set (as `os.Getenv`). */
fun env(name: String): String = getenv(name)

/** The SQLite file of the durable streams; SQLite is the only store. */
value class SqliteFile(val path: String)

fun sqlite(path: String): SqliteFile = SqliteFile(path)

@NatsDsl
class ServerOptionsBuilder {
    var host: String = "0.0.0.0"
    var port: Int = 4222
    var serverName: String = ""
    var drainTimeout: Duration = ServerOptions().drainTimeout
    private var httpPort: Int? = null
    @PublishedApi internal val limits = LimitsBuilder()
    @PublishedApi internal val auth = AuthBuilder()
    private var store: StoreBuilder? = null

    /** The client port; port 0 picks a free one (tests). */
    fun listen(host: String = this.host, port: Int) {
        this.host = host
        this.port = port
    }

    /** Monitoring over HTTP on [port]: `/varz`, `/connz`, `/subsz`, `/healthz`. */
    fun http(port: Int) {
        httpPort = port
    }

    inline fun limits(block: LimitsBuilder.() -> Unit) = limits.block()

    inline fun auth(block: AuthBuilder.() -> Unit) = auth.block()

    /** Durable streams in the SQLite [file]. */
    fun store(file: SqliteFile, block: StoreBuilder.() -> Unit = {}) {
        store = StoreBuilder(file.path).apply(block)
    }

    fun build(): ServerOptions = ServerOptions(
        host = host,
        port = port,
        httpPort = httpPort,
        serverName = serverName,
        limits = limits.build(),
        auth = auth.build(),
        store = store?.build(),
        drainTimeout = drainTimeout,
    ).validated()
}

@NatsDsl
class LimitsBuilder {
    private val defaults = Limits()
    var maxPayload: ByteSize = defaults.maxPayload
    var maxControlLine: ByteSize = defaults.maxControlLine
    var maxConnections: Int = defaults.maxConnections
    var maxSubscriptions: Int = defaults.maxSubscriptions
    var pingInterval: Duration = defaults.pingInterval
    var maxPingsOut: Int = defaults.maxPingsOut
    var authTimeout: Duration = defaults.authTimeout
    @PublishedApi internal val slowConsumer = SlowConsumerBuilder(defaults)

    /** When a client that does not read is cut off. */
    inline fun slowConsumer(block: SlowConsumerBuilder.() -> Unit) = slowConsumer.block()

    fun build(): Limits = Limits(
        maxPayload = maxPayload,
        maxControlLine = maxControlLine,
        maxConnections = maxConnections,
        maxSubscriptions = maxSubscriptions,
        pingInterval = pingInterval,
        maxPingsOut = maxPingsOut,
        authTimeout = authTimeout,
        writeDeadline = slowConsumer.writeDeadline,
        maxPending = slowConsumer.pendingBytes,
        noFastProducerStall = slowConsumer.noFastProducerStall,
    )
}

@NatsDsl
class SlowConsumerBuilder(defaults: Limits) {
    /** Bytes queued for one client at most. */
    var pendingBytes: ByteSize = defaults.maxPending
    /** How long one write to a client may block. */
    var writeDeadline: Duration = defaults.writeDeadline
    /** Never slow a producer down for a subscriber that falls behind (nats-server's `no_fast_producer_stall`). */
    var noFastProducerStall: Boolean = defaults.noFastProducerStall
}

@NatsDsl
class AuthBuilder {
    private val users = mutableListOf<UserAuth>()
    private val tokens = mutableListOf<TokenAuth>()

    fun user(name: String, password: String, block: PermissionsBuilder.() -> Unit = {}) {
        users.add(UserAuth(name, password, PermissionsBuilder().apply(block).build()))
    }

    fun token(token: String, block: PermissionsBuilder.() -> Unit = {}) {
        tokens.add(TokenAuth(token, PermissionsBuilder().apply(block).build()))
    }

    fun build(): AuthOptions = AuthOptions(users.toList(), tokens.toList())
}

@NatsDsl
class PermissionsBuilder {
    private val publish = RulesBuilder()
    private val subscribe = RulesBuilder()

    fun publish(block: RulesBuilder.() -> Unit) = publish.block()

    fun subscribe(block: RulesBuilder.() -> Unit) = subscribe.block()

    fun build(): Permissions = Permissions(publish.build(), subscribe.build())
}

@NatsDsl
class RulesBuilder {
    private val allow = mutableListOf<String>()
    private val deny = mutableListOf<String>()

    fun allow(vararg subjects: String) {
        allow.addAll(subjects)
    }

    fun deny(vararg subjects: String) {
        deny.addAll(subjects)
    }

    fun build(): SubjectRules = SubjectRules(allow.toList(), deny.toList())
}

@NatsDsl
class StoreBuilder(private val path: String) {
    private val streams = mutableListOf<StreamConfig>()
    private val defaults = StoreOptions(path)
    var batchSize: Int = defaults.batchSize
    var batchDelay: Duration = defaults.batchDelay

    fun stream(name: String, block: StreamBuilder.() -> Unit) {
        streams.add(StreamBuilder(name).apply(block).build())
    }

    fun build(): StoreOptions = StoreOptions(path, streams.toList(), batchSize, batchDelay)
}

@NatsDsl
class StreamBuilder(private val name: String) {
    private val subjects = mutableListOf<String>()
    private val consumers = mutableListOf<ConsumerConfig>()
    var maxAge: Duration = Duration(0L)
    var maxMsgs: Long = 0
    var maxBytes: ByteSize = ByteSize(0)

    /** The subjects (wildcards allowed) whose messages the stream keeps. */
    fun subjects(vararg subjects: String) {
        this.subjects.addAll(subjects)
    }

    fun consumer(name: String, block: ConsumerBuilder.() -> Unit = {}) {
        consumers.add(ConsumerBuilder(name).apply(block).build())
    }

    fun build(): StreamConfig = StreamConfig(name, subjects.toList(), maxAge, maxMsgs, maxBytes, consumers.toList())
}

@NatsDsl
class ConsumerBuilder(private val name: String) {
    private val defaults = ConsumerConfig(name)
    var ackWait: Duration = defaults.ackWait
    var maxDeliver: Int = defaults.maxDeliver
    var maxInFlight: Int = defaults.maxInFlight
    var start: StartPosition = defaults.start
    private var deliverSubject: String? = null

    /** A push consumer: messages go to [subject] as they come; without it the consumer is pulled. */
    fun deliverTo(subject: String) {
        deliverSubject = subject
    }

    fun build(): ConsumerConfig = ConsumerConfig(name, deliverSubject, ackWait, maxDeliver, maxInFlight, start)
}

/** The options themselves when they break no rule; else a [ConfigException] that lists every problem. */
fun ServerOptions.validated(): ServerOptions {
    val problems = buildList {
        fun check(ok: Boolean, problem: () -> String) {
            if (!ok) add(problem())
        }
        check(port in 0..65535) { "port must be in 0..65535, was $port" }
        httpPort?.let { check(it in 0..65535) { "http port must be in 0..65535, was $it" } }
        with(limits) {
            check(maxPayload.bytes > 0) { "maxPayload must be > 0, was $maxPayload" }
            check(maxPayload <= maxPending) { "maxPayload ($maxPayload) must not exceed slowConsumer.pendingBytes ($maxPending)" }
            check(maxControlLine.bytes > 0) { "maxControlLine must be > 0, was $maxControlLine" }
            check(maxConnections > 0) { "maxConnections must be > 0, was $maxConnections" }
            check(maxSubscriptions >= 0) { "maxSubscriptions must be >= 0, was $maxSubscriptions" }
            check(pingInterval.toLong() > 0) { "pingInterval must be > 0, was $pingInterval" }
            check(maxPingsOut > 0) { "maxPingsOut must be > 0, was $maxPingsOut" }
            check(authTimeout.toLong() > 0) { "authTimeout must be > 0, was $authTimeout" }
            check(writeDeadline.toLong() > 0) { "slowConsumer.writeDeadline must be > 0, was $writeDeadline" }
        }
        for (u in auth.users) {
            check(u.user.isNotEmpty()) { "a user needs a name" }
            check(u.password.isNotEmpty()) { "user '${u.user}' needs a password (was the environment variable set?)" }
            addAll(u.permissions.problems("user '${u.user}'"))
        }
        auth.users.groupBy { it.user }.filterValues { it.size > 1 }.keys.sorted().forEach { add("user '$it' is declared twice") }
        for (t in auth.tokens) {
            check(t.token.isNotEmpty()) { "a token must not be empty (was the environment variable set?)" }
            addAll(t.permissions.problems("a token"))
        }
        check(auth.tokens.map { it.token }.toSet().size == auth.tokens.size) { "a token is declared twice" }
        store?.let { addAll(it.problems()) }
    }
    if (problems.isNotEmpty()) throw ConfigException(problems)
    return this
}

private fun Permissions.problems(owner: String): List<String> = buildList {
    for ((kind, rules) in listOf("publish" to publish, "subscribe" to subscribe)) {
        for (s in rules.allow + rules.deny) if (!s.isValidSubjectText()) add("$owner: $kind permission '$s' is not a valid subject")
    }
}

private fun StoreOptions.problems(): List<String> = buildList {
    if (path.isEmpty()) add("store needs a file")
    if (batchSize <= 0) add("store batchSize must be > 0, was $batchSize")
    for (s in streams) addAll(s.problems())
    streams.groupBy { it.name }.filterValues { it.size > 1 }.keys.sorted().forEach { add("stream '$it' is declared twice") }
}

/** What is wrong with one stream and its consumers (the DSL and the `$GS.STREAM.CREATE` API check the same rules). */
fun StreamConfig.problems(): List<String> = buildList {
    if (!name.isToken()) add("stream name '$name' must be a non-empty token without '.', '*', '>' or spaces")
    if (subjects.isEmpty()) add("stream '$name' needs subjects")
    for (subject in subjects) {
        if (!subject.isValidSubjectText()) add("stream '$name': subject '$subject' is not a valid subject")
        if (subject.startsWith("\$GS.")) add("stream '$name': subject '$subject' is reserved (\$GS.>)")
    }
    if (maxMsgs < 0) add("stream '$name': maxMsgs must be >= 0, was $maxMsgs")
    for (c in consumers) addAll(c.problems(name))
    consumers.groupBy { it.name }.filterValues { it.size > 1 }.keys.sorted().forEach { add("stream '$name': consumer '$it' is declared twice") }
}

/** What is wrong with one consumer of [stream]. */
fun ConsumerConfig.problems(stream: String): List<String> = buildList {
    val owner = "stream '$stream' consumer '$name'"
    if (!name.isToken()) add("$owner: a consumer name must be a non-empty token without '.', '*', '>' or spaces")
    if (ackWait.toLong() <= 0) add("$owner: ackWait must be > 0, was $ackWait")
    if (maxDeliver <= 0) add("$owner: maxDeliver must be > 0, was $maxDeliver")
    if (maxInFlight <= 0) add("$owner: maxInFlight must be > 0, was $maxInFlight")
    deliverSubject?.let { if (!it.isValidSubjectText() || it.contains('*') || it.contains('>')) add("$owner: deliver subject '$it' must be a literal subject") }
}

private fun String.isToken(): Boolean = isNotEmpty() && none { it == '.' || it == '*' || it == '>' || it == ' ' }

private fun String.isValidSubjectText(): Boolean = runCatching { Subject(this) }.isSuccess

/**
 * The command line on top of the options: `-p <port>`, `-a <host>`, `--http <port>`, `--store <file>` (Go's `flag` takes one or
 * two dashes). A flag that is given wins over the DSL.
 */
fun ServerOptions.withFlags(args: List<String>): ServerOptions {
    val flags = newFlagSet("nats-gokt", ContinueOnError)
    val port = flags.int("p", -1, "client port (overrides the DSL)")
    val host = flags.string("a", "", "client host (overrides the DSL)")
    val http = flags.int("http", -1, "monitoring port (overrides the DSL)")
    val store = flags.string("store", "", "SQLite file of the streams (overrides the DSL)")
    flags.parse(args)
    var o = this
    port?.let { if (it >= 0) o = o.copy(port = it) }
    host?.let { if (it.isNotEmpty()) o = o.copy(host = it) }
    http?.let { if (it >= 0) o = o.copy(httpPort = it) }
    store?.let { if (it.isNotEmpty()) o = o.copy(store = (o.store ?: StoreOptions(it)).copy(path = it)) }
    return o.validated()
}
