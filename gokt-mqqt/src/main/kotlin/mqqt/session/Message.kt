package mqqt.session

import mqqt.codec.ProtocolVersion
import mqqt.codec.Properties
import mqqt.codec.Qos

/**
 * An application message as the broker routes it: immutable, shared by every subscriber it goes to (each subscriber gets
 * its own QoS, packet id and DUP flag at send time, not a copy of the message).
 */
class Message(
    val topic: String,
    val payload: ByteArray,
    val qos: Qos,
    val retain: Boolean,
    /** The client that published it (for MQTT 5 "no local"); empty for messages of the broker itself ($SYS). */
    val origin: String,
    /** Unix milliseconds when the broker received it. */
    val createdAt: Long,
    /** Unix milliseconds after which it is not delivered any more (MQTT 5 message expiry), `null` when it does not expire. */
    val expiresAt: Long? = null,
    /** MQTT 5 properties that go to subscribers (payload format, content type, response topic, correlation data, user properties). */
    val properties: Properties? = null,
) {
    fun isExpired(nowMillis: Long): Boolean = expiresAt?.let { nowMillis >= it } ?: false

    /** The same message with the retain flag set or cleared (stored retained copies keep the flag, live deliveries may not). */
    fun withRetain(retain: Boolean): Message =
        if (retain == this.retain) this else Message(topic, payload, qos, retain, origin, createdAt, expiresAt, properties)
}

/** What hooks and the ACL see of a connected client. */
class ClientInfo(
    val id: String,
    val username: String?,
    val remoteAddress: String,
    val version: ProtocolVersion,
)
