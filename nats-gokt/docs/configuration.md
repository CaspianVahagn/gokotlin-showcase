# Configuration

The configuration is code: `@DslMarker` builders, an immutable, validated `ServerOptions`, units as extension properties.

```kotlin
fun main() = natsServer {
    listen("0.0.0.0", 4222)
    http(8222)                                   // monitoring
    limits {
        maxPayload = 1.MiB
        maxConnections = 10_000
        pingInterval = 2.minutes
        maxPingsOut = 2
        slowConsumer { pendingBytes = 64.MiB; noFastProducerStall = false }
    }
    auth {
        user("alice", password = env("ALICE_PW")) {
            publish { allow("orders.>"); deny("orders.internal.>") }
            subscribe { allow("_INBOX.>", "orders.*.status") }
        }
        token(env("SERVICE_TOKEN")) { publish { allow(">") } }
    }
    store(sqlite("data/streams.db")) {
        stream("ORDERS") {
            subjects("orders.>")
            maxAge = 7.days
            consumer("billing") { ackWait = 30.seconds; maxDeliver = 5; maxInFlight = 256 }
        }
    }
}
```

`natsServer` applies the command line flags on top of the block (`natsServer(args) { }` takes them explicitly). `build()` validates the whole object and lists every problem at once (`ConfigException`), for example `maxPayload must be > 0, was 0 B; user 'alice' needs a password (was the environment variable set?)`. The DSL is tested as pure functions (`ConfigTest`). The stream API checks a stream with the same rules (`StreamConfig.problems()`).

The DSL compiles to plain struct setup. The profile `limits { maxConnections = 2; maxSubscriptions = 2; maxPayload = 64.bytes }` (`Profiles.kt`) is this Go in `gen/cmd/natsgokt/Profiles.go`:

```go
"limits": func(this *config.ServerOptionsBuilder) {
	this.Limits.MaxConnections = 2
	this.Limits.MaxSubscriptions = 2
	this.Limits.MaxPayload = config.NewByteSize(int64(64))
},
```

## Command line

The flags override the configuration in code: `-p <port>`, `-a <host>`, `--http <port>` (monitoring), `--store <file>` (SQLite file for streams), `--profile <name>` (a settings set of `Profiles.kt`, used by the comparison). SIGINT or SIGTERM drain the server: no new clients, a lame-duck `INFO` (`"ldm":true`) to every client, readers stop, queued messages are flushed within `drainTimeout` (10 s), then it exits 0.
