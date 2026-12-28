package mqqt.config

import go.os.getenv
import go.time.Duration
import gokotlin.GoName
import gokotlin.concurrent.seconds
import mqqt.auth.Access
import mqqt.auth.Acl
import mqqt.auth.AclRule
import mqqt.auth.Authenticator
import mqqt.auth.User
import mqqt.codec.MAX_VARINT
import mqqt.codec.ProtocolVersion
import mqqt.session.ClientInfo
import mqqt.session.Message
import mqqt.topic.TopicFilter
import mqqt.topic.matches

@DslMarker
annotation class BrokerDsl

/** An environment variable, empty when it is not set (the validation reports an empty password). Top-level, so that every block of the DSL sees it. */
fun env(name: String): String = getenv(name)

/** Where clients connect. */
sealed class Listener {
    abstract val address: String

    class Tcp(override val address: String) : Listener() {
        override fun toString(): String = "tcp($address)"
    }
}

/** What the broker does when a subscriber's outbound queue is full. */
enum class OnFullQueue {
    /** Drop QoS 0 messages; a QoS 1/2 message that does not fit disconnects the client (it stays in flight for the next session). */
    DropQos0ThenDisconnect,

    /** Drop whatever does not fit (QoS 1/2 messages stay in flight and are resent on reconnect). */
    Drop,

    /** Disconnect the client at once. */
    Disconnect,
}

/** Where sessions and retained messages live. */
sealed class StoreKind {
    object Memory : StoreKind() {
        override fun toString(): String = "memory"
    }

    class Sqlite(val path: String) : StoreKind() {
        override fun toString(): String = "sqlite($path)"
    }
}

class Limits(
    val maxPacketSize: ByteSize,
    val maxClients: Int,
    val maxInflight: Int,
    val keepAliveGrace: Double,
    val outboundQueue: Int,
    val onFullQueue: OnFullQueue,
    /** Messages kept beyond the in-flight window (QoS 1/2) for a session that is offline, or online with a full window. */
    val offlineQueue: Int,
    /** The keep-alive the broker uses for a client that sends 0 (0: none). */
    val serverKeepAlive: Int?,
    /** How long the broker waits for the first packet (CONNECT) of a new connection. */
    val connectTimeout: Duration,
)

/** The MQTT 5.0 limits the broker announces in its CONNACK. */
class Mqtt5Options(val receiveMaximum: Int, val topicAliasMaximum: Int)

class StoreOptions(
    val kind: StoreKind,
    val sessionExpiry: Duration,
    /** The PUBACK / PUBREC of a message the store keeps waits until the store committed it (SQLite; see README "Durability"). */
    val ackAfterCommit: Boolean = true,
)

class RetainedOptions(val enabled: Boolean, val maxMessages: Int)

/** Typed hooks for embedding the broker: they run on the goroutine of the client that caused them, so keep them short. */
class Hooks(
    val onConnect: List<(ClientInfo) -> Unit>,
    val onDisconnect: List<(ClientInfo) -> Unit>,
    val onPublish: List<PublishHook>,
    val onSubscribe: List<(ClientInfo, String) -> Unit>,
) {
    val isEmpty: Boolean get() = onConnect.isEmpty() && onDisconnect.isEmpty() && onPublish.isEmpty() && onSubscribe.isEmpty()

    companion object {
        val None = Hooks(emptyList(), emptyList(), emptyList(), emptyList())
    }
}

/** A publish hook with the filter it listens on (`null`: every message). */
class PublishHook(val filter: TopicFilter?, val block: (Message) -> Unit) {
    fun wants(topic: String): Boolean = filter?.let { matches(it.filter, topic) } ?: true
}

/** The validated, immutable configuration of a broker: what [brokerOptions] builds and the broker reads. */
class BrokerOptions(
    val listeners: List<Listener>,
    val httpAddress: String?,
    val protocols: Set<ProtocolVersion>,
    val mqtt5: Mqtt5Options,
    val limits: Limits,
    val authenticator: Authenticator,
    val acl: Acl,
    val retained: RetainedOptions,
    val store: StoreOptions,
    val hooks: Hooks,
    val sysInterval: Duration,
    val pprof: Boolean,
) {
    /** A copy with some settings replaced: what the command-line flags do. */
    fun copy(
        listeners: List<Listener> = this.listeners,
        httpAddress: String? = this.httpAddress,
        authenticator: Authenticator = this.authenticator,
        store: StoreOptions = this.store,
        sysInterval: Duration = this.sysInterval,
        pprof: Boolean = this.pprof,
    ): BrokerOptions = BrokerOptions(listeners, httpAddress, protocols, mqtt5, limits, authenticator, acl, retained, store, hooks, sysInterval, pprof)
}

/** The configuration has errors; [problems] lists every one of them, not only the first. */
class ConfigException(val problems: List<String>) : Exception("invalid broker configuration:\n  " + problems.joinToString("\n  "))

/** Builds and validates [BrokerOptions]; a pure function (no flags, no environment besides `env(..)` calls in the block). */
@GoName(name = "BuildBrokerOptions") // Go folds case: brokerOptions and BrokerOptions would clash
inline fun brokerOptions(block: BrokerBuilder.() -> Unit): BrokerOptions = BrokerBuilder().apply(block).build()

@BrokerDsl
class BrokerBuilder {
    private val listeners = mutableListOf<Listener>()
    private var httpAddress: String? = null
    @PublishedApi internal val protocolBuilder = ProtocolBuilder()
    @PublishedApi internal val limitsBuilder = LimitsBuilder()
    @PublishedApi internal val authBuilder = AuthBuilder()
    @PublishedApi internal val aclBuilder = AclBuilder()
    @PublishedApi internal val retainedBuilder = RetainedBuilder()
    @PublishedApi internal var storeBuilder = StoreBuilder(StoreKind.Memory)
    @PublishedApi internal val hooksBuilder = HooksBuilder()

    /** How often the `$SYS/broker/...` topics are published (0: never). */
    var sysInterval: Duration = 10.seconds

    /** Serve `net/http/pprof` on the HTTP port as well. */
    var pprof: Boolean = false

    fun tcp(address: String): Listener = Listener.Tcp(address)

    fun listen(listener: Listener) {
        listeners.add(listener)
    }

    /** The HTTP server for `/stats` (JSON). */
    fun http(address: String) {
        httpAddress = address
    }

    // the blocks are inline: `limits { maxInflight = 64 }` is `b.limits.MaxInflight = 64` in Go, no func literal
    inline fun protocol(block: ProtocolBuilder.() -> Unit) {
        protocolBuilder.block()
    }

    inline fun limits(block: LimitsBuilder.() -> Unit) = limitsBuilder.block()

    inline fun auth(block: AuthBuilder.() -> Unit) = authBuilder.block()

    inline fun acl(block: AclBuilder.() -> Unit) = aclBuilder.block()

    inline fun retained(block: RetainedBuilder.() -> Unit) = retainedBuilder.block()

    fun memory(): StoreKind = StoreKind.Memory

    fun sqlite(path: String): StoreKind = StoreKind.Sqlite(path)

    inline fun store(kind: StoreKind, block: StoreBuilder.() -> Unit = {}) {
        storeBuilder = StoreBuilder(kind).apply(block)
    }

    inline fun hooks(block: HooksBuilder.() -> Unit) = hooksBuilder.block()

    fun build(): BrokerOptions {
        val problems = mutableListOf<String>()
        if (listeners.isEmpty()) problems.add("listen: no listener (add listen(tcp(\":1883\")))")
        listeners.groupBy { it.address }.filter { it.value.size > 1 }.keys.sorted().forEach { problems.add("listen: $it is given twice") }
        for (l in listeners) if (!l.address.isHostPort()) problems.add("listen: '${l.address}' is not host:port")
        httpAddress?.let { if (!it.isHostPort()) problems.add("http: '$it' is not host:port") }
        if (sysInterval < 0.seconds) problems.add("sysInterval: must not be negative")
        val options = BrokerOptions(
            listeners = listeners.toList(),
            httpAddress = httpAddress,
            protocols = protocolBuilder.versions(),
            mqtt5 = protocolBuilder.build(problems),
            limits = limitsBuilder.build(problems),
            authenticator = authBuilder.build(problems),
            acl = aclBuilder.build(problems),
            retained = retainedBuilder.build(problems),
            store = storeBuilder.build(problems),
            hooks = hooksBuilder.build(),
            sysInterval = sysInterval,
            pprof = pprof,
        )
        if (problems.isNotEmpty()) throw ConfigException(problems)
        return options
    }
}

private fun String.isHostPort(): Boolean {
    val colon = lastIndexOf(':')
    if (colon < 0) return false
    val port = substring(colon + 1).toIntOrNull() ?: return false
    return port in 0..65535
}

@BrokerDsl
class ProtocolBuilder {
    private val versions = mutableSetOf<ProtocolVersion>()

    /** How many QoS 1/2 PUBLISH of a 5.0 client may wait for their PUBREL / PUBACK at once (CONNACK Receive Maximum). */
    var receiveMaximum: Int = 1024

    /** The highest topic alias a 5.0 client may use (CONNACK Topic Alias Maximum); 0: no aliases. */
    var topicAliasMaximum: Int = 65535

    fun v311() {
        versions.add(ProtocolVersion.V311)
    }

    fun v5() {
        versions.add(ProtocolVersion.V5)
    }

    fun versions(): Set<ProtocolVersion> = if (versions.isEmpty()) setOf(ProtocolVersion.V311, ProtocolVersion.V5) else versions.toSet()

    fun build(problems: MutableList<String>): Mqtt5Options {
        if (receiveMaximum !in 1..65535) problems.add("protocol.receiveMaximum: $receiveMaximum, must be 1..65535")
        if (topicAliasMaximum !in 0..65535) problems.add("protocol.topicAliasMaximum: $topicAliasMaximum, must be 0..65535")
        return Mqtt5Options(receiveMaximum, topicAliasMaximum)
    }
}

@BrokerDsl
class LimitsBuilder {
    var maxPacketSize: ByteSize = 256.KiB
    var maxClients: Int = 100_000
    var maxInflight: Int = 64
    var keepAliveGrace: Double = 1.5
    var outboundQueue: Int = 1024
    var onFullQueue: OnFullQueue = OnFullQueue.DropQos0ThenDisconnect
    var offlineQueue: Int = 1000
    var serverKeepAlive: Int? = null
    var connectTimeout: Duration = 10.seconds

    // the policies by their bare names inside limits { }: `onFullQueue = DropQos0ThenDisconnect`
    inline val DropQos0ThenDisconnect: OnFullQueue get() = OnFullQueue.DropQos0ThenDisconnect
    inline val Drop: OnFullQueue get() = OnFullQueue.Drop
    inline val Disconnect: OnFullQueue get() = OnFullQueue.Disconnect

    fun build(problems: MutableList<String>): Limits {
        if (maxPacketSize < 16.bytes || maxPacketSize.bytes > MAX_VARINT) problems.add("limits.maxPacketSize: $maxPacketSize is outside 16 B .. 256 MiB")
        if (maxClients < 1) problems.add("limits.maxClients: $maxClients, must be at least 1")
        if (maxInflight !in 1..65535) problems.add("limits.maxInflight: $maxInflight is outside 1..65535")
        if (keepAliveGrace < 1.0) problems.add("limits.keepAliveGrace: $keepAliveGrace, must be at least 1.0 ([MQTT-3.1.2-24] allows 1.5)")
        if (outboundQueue < 1) problems.add("limits.outboundQueue: $outboundQueue, must be at least 1")
        if (offlineQueue < 0) problems.add("limits.offlineQueue: $offlineQueue, must not be negative")
        serverKeepAlive?.let { if (it !in 0..65535) problems.add("limits.serverKeepAlive: $it is outside 0..65535") }
        if (connectTimeout <= 0.seconds) problems.add("limits.connectTimeout: must be positive")
        return Limits(maxPacketSize, maxClients, maxInflight, keepAliveGrace, outboundQueue, onFullQueue, offlineQueue, serverKeepAlive, connectTimeout)
    }
}

@BrokerDsl
class AuthBuilder {
    private val users = mutableListOf<User>()

    /** Whether clients without a user name may connect; by default only when no user is listed. */
    var allowAnonymous: Boolean? = null

    /** A user, or a glob over user names (`sensor-*`), with its password. */
    fun user(name: String, password: String) {
        users.add(User(name, password))
    }

    fun build(problems: MutableList<String>): Authenticator {
        for (u in users) {
            if (u.pattern.isEmpty()) problems.add("auth: a user with an empty name")
            if (u.password.isEmpty()) problems.add("auth: user '${u.pattern}' has an empty password (is the environment variable set?)")
        }
        val anonymous = allowAnonymous ?: users.isEmpty()
        return if (users.isEmpty() && anonymous) Authenticator.Open else Authenticator(users.toList(), anonymous)
    }
}

@BrokerDsl
class AclBuilder {
    @PublishedApi internal val rules = mutableListOf<AclRule>()

    /** What a client that no rule names may do. */
    var fallback: Access = Access.Allow
    inline val Allow: Access get() = Access.Allow
    inline val Deny: Access get() = Access.Deny

    /** `"sensor-*" may { publish("sensors/%c/#") }`: the clients whose user name matches the glob may do this. */
    inline infix fun String.may(block: AclRuleBuilder.() -> Unit) {
        rules.add(AclRuleBuilder().apply(block).rule(Access.Allow, this))
    }

    /** `"guest" mayNot { publish("#") }` */
    inline infix fun String.mayNot(block: AclRuleBuilder.() -> Unit) {
        rules.add(AclRuleBuilder().apply(block).rule(Access.Deny, this))
    }

    /** A rule for every client. */
    inline fun allow(block: AclRuleBuilder.() -> Unit) {
        rules.add(AclRuleBuilder().apply(block).rule(Access.Allow, null))
    }

    inline fun deny(block: AclRuleBuilder.() -> Unit) {
        rules.add(AclRuleBuilder().apply(block).rule(Access.Deny, null))
    }

    fun build(problems: MutableList<String>): Acl {
        for ((i, rule) in rules.withIndex()) {
            if (rule.publish.isEmpty() && rule.subscribe.isEmpty()) problems.add("acl: rule ${i + 1} (${rule.who ?: "everyone"}) names no topic")
            for (f in rule.publish + rule.subscribe) {
                // %c / %u stand for a single level, so the filter is checked with a placeholder level
                if (TopicFilter.parse(f.replace("%c", "c").replace("%u", "u")) == null) problems.add("acl: rule ${i + 1}: '$f' is not a valid topic filter")
            }
        }
        return if (rules.isEmpty() && fallback == Access.Allow) Acl.AllowAll else Acl(rules.toList(), fallback)
    }
}

@BrokerDsl
class AclRuleBuilder {
    private val publish = mutableListOf<String>()
    private val subscribe = mutableListOf<String>()

    fun publish(vararg filters: String) {
        publish.addAll(filters)
    }

    fun subscribe(vararg filters: String) {
        subscribe.addAll(filters)
    }

    /** Both publish and subscribe. */
    fun pubsub(vararg filters: String) {
        publish.addAll(filters)
        subscribe.addAll(filters)
    }

    fun rule(access: Access, who: String?): AclRule = AclRule(access, who, publish.toList(), subscribe.toList())
}

@BrokerDsl
class RetainedBuilder {
    var enabled: Boolean = true
    var maxMessages: Int = 100_000

    fun build(problems: MutableList<String>): RetainedOptions {
        if (maxMessages < 0) problems.add("retained.maxMessages: $maxMessages, must not be negative")
        return RetainedOptions(enabled, maxMessages)
    }
}

@BrokerDsl
class StoreBuilder(val kind: StoreKind) {
    /** How long a disconnected persistent session is kept (MQTT 5 clients may ask for less). */
    var sessionExpiry: Duration = 2.days

    /**
     * Acknowledge a QoS 1/2 message that the store keeps only after its commit (default): an acknowledged message survives a
     * crash. `false` acknowledges at once and commits in the background, faster for one publisher that waits for each ack,
     * and loses the last acknowledged messages in a crash.
     */
    var ackAfterCommit: Boolean = true

    fun build(problems: MutableList<String>): StoreOptions {
        if (sessionExpiry <= 0.seconds) problems.add("store.sessionExpiry: must be positive")
        if (kind is StoreKind.Sqlite && kind.path.isEmpty()) problems.add("store: sqlite path is empty")
        return StoreOptions(kind, sessionExpiry, ackAfterCommit)
    }
}

@BrokerDsl
class HooksBuilder {
    private val onConnect = mutableListOf<(ClientInfo) -> Unit>()
    private val onDisconnect = mutableListOf<(ClientInfo) -> Unit>()
    private val onPublish = mutableListOf<PublishHook>()
    private val onSubscribe = mutableListOf<(ClientInfo, String) -> Unit>()

    /** A topic filter for [onPublish]; an invalid filter is a configuration error. */
    fun filter(f: String): TopicFilter = TopicFilter.parse(f) ?: throw ConfigException(listOf("hooks: '$f' is not a valid topic filter"))

    fun onConnect(block: (ClientInfo) -> Unit) {
        onConnect.add(block)
    }

    fun onDisconnect(block: (ClientInfo) -> Unit) {
        onDisconnect.add(block)
    }

    fun onPublish(filter: TopicFilter? = null, block: (Message) -> Unit) {
        onPublish.add(PublishHook(filter, block))
    }

    fun onSubscribe(block: (ClientInfo, String) -> Unit) {
        onSubscribe.add(block)
    }

    fun build(): Hooks =
        if (onConnect.isEmpty() && onDisconnect.isEmpty() && onPublish.isEmpty() && onSubscribe.isEmpty()) Hooks.None
        else Hooks(onConnect.toList(), onDisconnect.toList(), onPublish.toList(), onSubscribe.toList())
}
