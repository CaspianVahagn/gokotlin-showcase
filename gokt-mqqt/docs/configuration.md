# Configuration

The configuration is Kotlin® code: `@DslMarker` builders, units as extension properties and a validated immutable `BrokerOptions` (`ConfigException` lists every problem at once). It is tested as pure functions (`ConfigTest`, `AclTest`).

```kotlin
fun main() = mqttBroker {
    listen(tcp(":1883"))
    http(":8080")                                     // /stats
    protocol { v311(); v5() }
    limits {
        maxPacketSize = 256.KiB
        maxClients = 50_000
        maxInflight = 64
        keepAliveGrace = 1.5
        outboundQueue = 1024
        onFullQueue = DropQos0ThenDisconnect
    }
    auth {
        user("sensor-*", password = env("SENSOR_PW"))
        user("dashboard", password = env("DASH_PW"))
    }
    acl {
        "sensor-*" may { publish("sensors/%c/#") }    // %c = client id, %u = user name
        "dashboard" may { subscribe("sensors/#", "\$SYS/#") }
        deny { publish("\$SYS/#") }                   // first match wins
    }
    retained { maxMessages = 100_000 }
    store(sqlite("data/mqtt.db")) { sessionExpiry = 7.days; ackAfterCommit = true }
    hooks {
        onConnect { client -> log.info("connected ${client.id}") }
        onPublish(filter("audit/#")) { msg -> audit(msg) }
    }
}
```

Every block is an `inline` function over a builder, so in Go it is plain struct setup. The `limits { }` block of `src/main/kotlin/Main.kt` becomes this in `gen/cmd/goktmqqt/Main.go`:

```go
_t5 := _t4.LimitsBuilder
_t5.MaxPacketSize = config.NewByteSize(int64(256) * 1024)
_t5.MaxInflight = 64
_t5.OutboundQueue = 1024
_t5.OnFullQueue = config.OnFullQueueDropQos0ThenDisconnect
```

`256.KiB` is a value class (`ByteSize`, a Go `int64`). The ACL is a list of rules. A rule names a user pattern (or everyone); the first rule that matches the client, the action and the topic decides. `%c` (client id) and `%u` (user name) are expanded per client and may only fill a whole topic level.

## Command line

The flags override the configuration in code: `-p <port>` (every TCP listener), `--http <addr>` (`/stats`), `--store <file>` (SQLite), `--sys-interval <duration>` (0: no `$SYS` topics), `--pprof` (`net/http/pprof` on the HTTP server), `--parity-auth` (user `alice` with password `secret`, no anonymous clients; used by the comparison).
