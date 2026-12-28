package natsgokt

import gokotlin.concurrent.milliseconds
import natsgokt.config.ServerOptionsBuilder
import natsgokt.config.bytes

/**
 * The server settings of the parity sessions that need more than the defaults (`@profile <name>` in a session file of
 * tools/sessions). Each is the DSL twin of the nats-server file tools/sessions/profiles/(name).conf.
 */
val parityProfiles: Map<String, ServerOptionsBuilder.() -> Unit> = mapOf(
    "default" to {},
    "limits" to {
        limits {
            maxConnections = 2
            maxSubscriptions = 2
            maxPayload = 64.bytes
        }
    },
    "auth" to {
        auth {
            user("alice", password = "secret") {
                publish { allow("orders.>", "_INBOX.>"); deny("orders.secret") }
                subscribe { allow("orders.*", "_INBOX.>"); deny("orders.secret") }
            }
            user("bob", password = "pw")
        }
    },
    "token" to {
        auth { token("s3cr3t") }
        limits { authTimeout = 500.milliseconds }
    },
    "keepalive" to {
        limits {
            pingInterval = 300.milliseconds
            maxPingsOut = 2
        }
    },
)
