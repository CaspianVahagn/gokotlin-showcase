package natsgokt

import gokotlin.concurrent.minutes
import natsgokt.config.*
import natsgokt.server.natsServer

/**
 * nats-gokt: the configuration is this code; the flags `-p`, `-a`, `--http`, `--store` override it, and `--profile <name>` adds one
 * of the [parityProfiles] (the settings the parity sessions need, the same as the nats-server file tools/sessions/profiles/(name).conf).
 */
fun main(args: Array<String>) {
    val (profile, flags) = splitProfile(args.toList())
    natsServer(flags) {
        listen(port = 4222)
        limits {
            maxPayload = 1.MiB
            pingInterval = 2.minutes
        }
        profile?.let { parityProfiles.getValue(it)() }
    }
}

/** `--profile <name>` out of the arguments, the rest for the flags. */
private fun splitProfile(args: List<String>): Pair<String?, List<String>> {
    val i = args.indexOfFirst { it == "--profile" || it == "-profile" }
    if (i < 0 || i + 1 >= args.size) return Pair(null, args)
    return Pair(args[i + 1], args.filterIndexed { k, _ -> k != i && k != i + 1 })
}
