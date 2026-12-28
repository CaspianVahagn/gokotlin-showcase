import mqqt.broker.mqttBroker
import mqqt.config.KiB

/** gokt-mqqt: the broker as the configuration DSL sets it up; `-p`, `--http`, `--store`, `--sys-interval` override (see `--help`). */
fun main() = mqttBroker {
    listen(tcp(":1883"))
    protocol { v311(); v5() }
    limits {
        maxPacketSize = 256.KiB
        maxInflight = 64
        outboundQueue = 1024
        onFullQueue = DropQos0ThenDisconnect
    }
    retained { maxMessages = 100_000 }
}
