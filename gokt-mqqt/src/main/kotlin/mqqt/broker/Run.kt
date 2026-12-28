package mqqt.broker

import go.context.background
import go.os.args
import go.os.exit
import go.os.signal.notifyContext
import go.os.interrupt
import go.syscall.SIGTERM
import mqqt.config.BrokerBuilder
import mqqt.config.ConfigException
import mqqt.config.brokerOptions
import mqqt.config.withFlags

/**
 * The program: builds the options with the DSL, applies the command-line flags, runs the broker until SIGINT / SIGTERM.
 * An invalid configuration prints every problem and exits with 2.
 */
inline fun mqttBroker(block: BrokerBuilder.() -> Unit) {
    val options = try {
        brokerOptions(block).withFlags(args.drop(1)).options
    } catch (e: ConfigException) {
        println(e.message)
        exit(2)
        return
    }
    runBroker(Broker(options))
}

fun runBroker(broker: Broker) {
    val (ctx, stop) = notifyContext(background(), interrupt, SIGTERM)
    try {
        val addresses = broker.bind()
        println("gokt-mqqt listening on ${addresses.joinToString(", ")}")
        broker.serve(ctx)
    } finally {
        stop()
    }
}
