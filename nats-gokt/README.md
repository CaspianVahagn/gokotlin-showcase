# nats-gokt

A server of the NATS client protocol written in Kotlin for gokt, a compiler that turns Kotlin source code into Go. It is a port of the core of [nats-io/nats-server](https://github.com/nats-io/nats-server) (v2.15.4, Apache 2.0): publish and subscribe, queue groups, headers, request and reply, permissions, limits and monitoring, configured with a Kotlin DSL, plus small durable streams of its own design on SQLite. It tries to show a concurrent network server written this way and the Go that comes out. nats-server does far more than this port. The comparison tools use [natscli](https://github.com/nats-io/natscli) (v0.5.2).

## Run and test

Needs Go 1.26 or newer, JDK 25 and the compiler `gokt`.

```bash
scripts/build.sh                                       # gokt build + go build: build/nats-gokt
build/nats-gokt -a 127.0.0.1 -p 4222 --http 8222       # any NATS client connects to it
gokt test -- -race                                     # needs build/nats-gokt for the nats.go tests
acceptance/run.sh build/nats-gokt                      # 103 cases against the recorded answers of nats-server
scripts/fetch-reference.sh                             # nats-server and natscli into reference/ and build/
scripts/parity.sh                                      # scripted sessions against both servers, byte compared
scripts/bench.sh                                       # throughput and latency of both (idle machine)
```

The [acceptance data](acceptance/README.md) holds 103 cases recorded from nats-server; the port gives the same answer in all of them ([acceptance/RESULT.md](acceptance/RESULT.md)). Structure, protocol coverage and streams are in [docs/protocol.md](docs/protocol.md), the flags and the DSL in [docs/configuration.md](docs/configuration.md).

## Kotlin and the Go it becomes

Queueing one message for one client (`server/Client.kt`):

```kotlin
val pending = if (headerSize >= 0 && !headers.load()) {
    // a client without headers support gets the body only, as a MSG
    out.msg(subject, sub.sid, reply, -1, payload.view(headerSize))
} else {
    out.msg(subject, sub.sid, reply, headerSize, payload)
}
```

```go
var pending int
if headerSize >= 0 && !c.headers.Load() {
	// a client without headers support gets the body only, as a MSG
	pending = c.Out.Msg(subject_, sub.Sid, reply, -1, payload[headerSize:len(payload):len(payload)])
} else {
	pending = c.Out.Msg(subject_, sub.Sid, reply, headerSize, payload)
}
```

A block of the configuration DSL (`Profiles.kt`) is inline and leaves only the assignments:

```kotlin
limits { maxConnections = 2; maxSubscriptions = 2; maxPayload = 64.bytes }
```

```go
this.Limits.MaxConnections = 2
this.Limits.MaxSubscriptions = 2
this.Limits.MaxPayload = config.NewByteSize(int64(64))
```

## Lines of code

nats-server has 116399 lines of Go in `server/` without tests, blank lines and comments, because it also does clustering, leaf nodes, gateways, accounts, TLS, websockets, MQTT and JetStream. A comparison of whole programs would say nothing, so `scripts/loc-fair.sh` counts shared features only: both servers run the same workload with coverage on, and the lines that ran are counted in `parser.go`, `sublist.go`, `client.go`, `server.go`, `auth.go`, `monitor.go` and `opts.go` of nats-server and in the matching parts of the port.

| area | nats-server | Kotlin | generated Go |
|---|---:|---:|---:|
| protocol | 457 | 370 | 554 |
| subjects | 605 | 206 | 414 |
| server | 2027 | 683 | 1008 |
| auth | 64 | 63 | 151 |
| monitoring | 485 | 203 | 308 |
| configuration | 193 | 246 | 385 |
| total | 3831 | 1771 | 2820 |

The result is an estimate. Features that only one of the two has are left out by name, as are helpers of nats-server picked by hand (438 lines), its configuration file parser (191) and the streams of the port; nats-server's shared code still carries hooks for its other features. Counting every function that was used, not only the lines that ran, gives 5820, 1902 and 3251. The whole port, streams included, is 2694 lines of Kotlin and 5585 of Go (`scripts/loc.sh`).

## Numbers

<!-- numbers -->
`scripts/bench.sh`, original and port in turns on a Ryzen 7 3700X (8 cores, 16 threads), Linux, Go 1.27. The ranges are the lowest and the highest run, with typical machine noise. Speed of the port: above 1 the port is faster, below 1 the original.

| Scenario | Payload | nats-server | nats-gokt | Speed of the port |
|---|---:|---:|---:|---:|
| publish | 16 B | 2.75 M to 4.48 M | 6.21 M to 7.88 M | 1.76 to 2.26 |
| publish | 128 B | 3.33 M to 4.17 M | 4.47 M to 6.17 M | 1.34 to 1.58 |
| publish | 1024 B | 1.30 M to 1.43 M | 1.34 M to 1.98 M | 0.94 to 1.38 |
| one to one | 16 B | 1.40 M to 2.02 M | 2.23 M to 2.95 M | 1.37 to 1.92 |
| one to one | 128 B | 1.01 M to 1.30 M | 1.95 M to 2.38 M | 1.50 to 2.37 |
| one to one | 1024 B | 866 k to 1.13 M | 860 k to 889 k | 0.78 to 1.00 |
| one to many | 16 B | 279 k to 281 k | 570 k to 598 k | 2.03 to 2.14 |
| one to many | 128 B | 202 k to 210 k | 320 k to 523 k | 1.59 to 2.49 |
| one to many | 1024 B | 145 k to 150 k | 264 k to 283 k | 1.76 to 1.91 |
| queue group | 16 B | 1.42 M to 1.53 M | 3.38 M to 3.52 M | 2.21 to 2.47 |
| queue group | 128 B | 1.08 M to 1.24 M | 2.59 M to 2.98 M | 2.40 to 2.55 |
| queue group | 1024 B | 718 k to 831 k | 1.35 M to 1.50 M | 1.80 to 1.87 |
| request and reply | 16 B | 7.0 k to 7.8 k | 8.0 k to 9.3 k | 1.06 to 1.25 |
| request and reply | 128 B | 6.8 k to 9.6 k | 7.0 k to 9.2 k | 0.94 to 1.35 |
| request and reply | 1024 B | 7.0 k to 9.0 k | 7.3 k to 8.1 k | 0.90 to 1.07 |

Messages per second, three runs, 500,000 messages (20,000 requests), 16 to 1024 bytes. nats-server does more for each message, see below.
<!-- /numbers -->

See the [overview](../README.md) for all projects.

## Differences and limits

- A connection that ends in the ordinary way (the client closes or resets it, or breaks the protocol) leaves no log line. Any other failure ends only its client, with one line: error type, message and Kotlin line.
- No TLS, NKeys or JWT, accounts, clustering, gateways, leaf nodes, JetStream, MQTT or websockets. The streams are not JetStream. More in [docs/differences.md](docs/differences.md).
- The port does much less per message than nats-server, which has to check for all of the above on the way. This explains a part of any difference in speed in its favour.
- With payloads of 1 KiB the port can be slightly behind nats-server.
- Each client has one output buffer that grows by copying and keeps its size, and a second one of the same kind that is swapped with it; nats-server uses pooled blocks. With large payloads and slow readers this costs memory.
- Three goroutines per connection (reader, writer, keepalive), where nats-server uses timers. Every queued message takes the subscriber's lock.
- Request and reply uses a new inbox subject for every request, which misses the match cache of the connection and allocates. The cache is also emptied when any subscription changes.

## Licences

Own code under Apache 2.0, see [../LICENSE](../LICENSE). The port is derived from nats-server, rewritten in Kotlin, so the files are changed ones; the licence of nats-server is in [LICENSE-nats-server](LICENSE-nats-server), that of natscli in [LICENSE-natscli](LICENSE-natscli).
