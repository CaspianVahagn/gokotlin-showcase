package mqqt.broker

import go.context.Context
import go.time.Duration
import go.time.now
import gokotlin.concurrent.onDone
import gokotlin.concurrent.onTick
import gokotlin.concurrent.ticker
import mqqt.codec.Qos
import mqqt.session.Message
import mqqt.session.Session
import mqqt.topic.Subscription

const val BROKER_VERSION = "gokt-mqqt 0.1.0"

/** The `$SYS/broker/...` topics and their current values (retained, so a new subscriber sees them at once). */
fun Broker.sysTopics(): List<Pair<String, String>> = listOf(
    "\$SYS/broker/version" to BROKER_VERSION,
    "\$SYS/broker/uptime" to stats.uptimeSeconds.toString(),
    "\$SYS/broker/clients/connected" to stats.clientsConnected.load().toString(),
    "\$SYS/broker/clients/maximum" to stats.clientsMaximum.load().toString(),
    "\$SYS/broker/clients/total" to stats.clientsTotal.load().toString(),
    "\$SYS/broker/messages/received" to stats.messagesReceived.load().toString(),
    "\$SYS/broker/messages/sent" to stats.messagesSent.load().toString(),
    "\$SYS/broker/messages/dropped" to stats.messagesDropped.load().toString(),
    "\$SYS/broker/packets/received" to stats.packetsReceived.load().toString(),
    "\$SYS/broker/packets/sent" to stats.packetsSent.load().toString(),
    "\$SYS/broker/bytes/received" to stats.bytesReceived.load().toString(),
    "\$SYS/broker/bytes/sent" to stats.bytesSent.load().toString(),
    "\$SYS/broker/subscriptions/count" to subscriptions.size.toString(),
    "\$SYS/broker/retained/count" to retained.size.toString(),
    "\$SYS/broker/sessions/count" to sessionCount.toString(),
)

/** Publishes the `$SYS` topics once. */
fun Broker.publishSys(scratch: MutableList<Subscription<Session>>) {
    val at = now().unixMilli()
    for ((topic, value) in sysTopics()) {
        val m = Message(topic, value.encodeToByteArray(), Qos.AtMostOnce, true, "", at)
        retained.set(topic, m)
        route(m, scratch)
    }
}

/** Publishes the `$SYS` topics every [interval] until [ctx] ends. */
fun Broker.runSys(ctx: Context, interval: Duration) {
    val scratch = mutableListOf<Subscription<Session>>()
    publishSys(scratch)
    val t = ticker(interval)
    try {
        while (true) {
            select {
                onTick(t) { publishSys(scratch) }
                onDone(ctx) { return }
            }
        }
    } finally {
        t.stop()
    }
}
