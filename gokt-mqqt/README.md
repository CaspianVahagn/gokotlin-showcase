# gokt-mqqt

An MQTT broker (3.1.1 and 5.0) written in Kotlin for gokt, a compiler that turns Kotlin source code into Go. It is a port in behaviour of the Go broker [mochi-mqtt/server](https://github.com/mochi-mqtt/server) (v2.7.9, MIT) for the parts listed in [docs/protocol.md](docs/protocol.md), with an SQLite store and a configuration DSL of its own. It tries to show a stateful concurrent network server written this way: sealed classes for the packets, goroutines, channels and locks for the connections, and the Go that comes out.

## Run and test

Needs Go 1.26 or newer, JDK 25 and the compiler `gokt`.

```bash
gokt build && go build -o build/gokt-mqqt ./gen/cmd/goktmqqt
build/gokt-mqqt -p 1883                                # mosquitto_sub -h localhost -t 'sensors/#' -v
gokt test -- -race ./...                               # protocol tests and Go MQTT clients driven from Kotlin
acceptance/run.sh build/gokt-mqqt                      # 143 cases against the recorded answers of mochi-mqtt
scripts/build.sh                                       # this broker, mochi-mqtt (tools/mochi-ref) and the tools
scripts/parity.sh                                      # scripted sessions against both brokers, byte compared
scripts/bench.sh                                       # throughput, latency and memory of both (idle machine)
```

The [acceptance data](acceptance/README.md) holds 143 cases recorded from mochi-mqtt. The port gives the same answer in 111 and a documented different one in 32 ([acceptance/RESULT.md](acceptance/RESULT.md)).

The flags and the configuration DSL are in [docs/configuration.md](docs/configuration.md).

## Kotlin and the Go it becomes

Delivering a message to one session is a `when` under the session's lock (`session/Session.kt`):

```kotlin
fun deliver(message: Message, qos: Qos, retain: Boolean, subscriptionId: Int? = null): Delivery = lock.withLock {
    val o = outlet
    val at = now().unixMilli()
    when {
        message.isExpired(at) -> Delivery.Dropped // [MQTT-3.3.2-5]
        qos == Qos.AtMostOnce -> if (o == null) Delivery.Dropped else sendAtMostOnce(o, message, retain, subscriptionId, at)
        o == null || inflight.size >= window -> enqueue(message, qos, retain, subscriptionId)
```

```go
func (s *Session) Deliver(message *Message, qos codec.Qos, retain bool, subscriptionId *int) Delivery {
	s.Lock.Lock()
	defer s.Lock.Unlock()
	o := s.outlet
	at := time.Now().UnixMilli()
	// [MQTT-3.3.2-5]
	if message.IsExpired(at) {
		return DeliveryDropped
	}
```

## Lines of code

Without blank lines, comments and tests, counted by `scripts/loc.sh` (run `scripts/fetch-reference.sh` first). The original column is these files of mochi-mqtt: `packets/`, `topics.go`, `clients.go`, `inflight.go`, `server.go`, `hooks.go`, the TCP and statistics listeners, `system/`, `hooks/auth/`, the storage model and the bolt store, and `config/config.go`.

| area | original Go | Kotlin | generated Go |
|---|---:|---:|---:|
| packet codec | 1611 | 792 | 2075 |
| topics | 613 | 244 | 604 |
| sessions | 627 | 233 | 499 |
| broker | 2314 | 943 | 1679 |
| auth and ACL | 273 | 77 | 237 |
| store | 569 | 422 | 1058 |
| configuration | 137 | 364 | 775 |
| total | 6144 | 3075 | 6927 |

The match is approximate. mochi-mqtt does more in these files (hooks with about forty events, WebSocket and Unix socket listeners, MQTT 3.1, an inline client), and its other storage backends are not counted. The port has its own parts: an SQLite store and a larger configuration DSL. All of mochi-mqtt without tests and examples is 8062 lines.

## Numbers

<!-- numbers -->
`RUNS=4 DURATION=5s scripts/bench.sh`, original and port in turns on a Ryzen 7 3700X (8 cores, 16 threads), Linux, Go 1.27. The ranges are the lowest and the highest run, with typical machine noise. Speed of the port: above 1 the port is faster, below 1 the original.

| Scenario | mochi-mqtt | gokt-mqqt | Speed of the port | Peak memory, original / port |
|---|---:|---:|---:|---:|
| publish only, QoS 0 | 130,000 to 137,000 | 131,000 to 138,000 | 0.95 to 1.06 | 19 / 22 MB |
| one to one, QoS 0 | 26,170 to 31,230 | 25,270 to 31,550 | 0.85 to 1.21 | 18 / 20 MB |
| one to one, QoS 1 | 26,570 to 26,780 | 27,180 to 27,370 | 1.02 to 1.03 | 19 / 21 MB |
| one to one, QoS 2 | 13,720 to 14,090 | 9,980 to 10,140 | 0.71 to 0.73 | 30 / 21 MB |
| the same, equal window | 10,100 to 10,320 | 9,980 to 10,080 | 0.97 to 0.99 | 18 / 21 MB |
| one to one, QoS 1, 4 KiB | 19,680 to 19,970 | 20,800 to 21,210 | 1.05 to 1.08 | 18 / 21 MB |
| one to 100, QoS 0 | 315,000 to 317,000 | 513,000 to 526,000 | 1.62 to 1.66 | 28 / 38 MB |
| one to 100, QoS 1 | 140,000 to 141,000 | 128,000 to 130,000 | 0.91 to 0.92 | 42 / 43 MB |
| the same, equal window | 99,020 to 99,990 | 125,000 to 129,000 | 1.26 to 1.29 | 36 / 45 MB |
| 100 to one, QoS 0 | 3,960 to 4,270 | 3,020 to 4,510 | 0.76 to 1.13 | 45 / 29 MB |
| 100 to one, QoS 1 | 2,580 to 2,820 | 1,450 to 1,740 | 0.53 to 0.67 | 94 / 28 MB |
| the same, equal window | 1,040 to 1,190 | 1,390 to 1,680 | 1.25 to 1.50 | 42 / 29 MB |
| shared subscription, QoS 1 | 25,020 to 25,220 | 25,930 to 26,010 | 1.03 to 1.04 | 20 / 23 MB |
| 10,000 retained messages | 29,720 to 32,290 | 22,910 to 34,320 | 0.74 to 1.15 | 316 / 38 MB |
| stored session, publish | 5,920 to 6,920 | 5,060 to 5,610 | 0.81 to 0.94 | 24 / 24 MB |
| stored session, delivery | 11,080 to 17,360 | 31,730 to 32,540 | 1.87 to 2.91 | 24 / 24 MB |

Messages per second, 256 bytes unless noted; for the lines with 100 subscribers, deliveries. "Equal window" gives mochi-mqtt the limit of 64 unacknowledged messages that the port has. The stripped programs have 12.0 MiB (with SQLite) and 8.9 MiB.
<!-- /numbers -->

See the [overview](../README.md) for all projects.

## Differences and limits

- A connection that ends in the ordinary way (the client closes or resets it, stays silent past its keep-alive, or breaks the protocol) leaves no log line. Any other failure ends only that connection, with one line on stderr: error type, message and Kotlin line.
- Behaviour differs from mochi-mqtt where the port follows the text of the standard more strictly; the list is in [docs/differences.md](docs/differences.md). No TLS, WebSocket, bridging or clustering, and none of mochi-mqtt's hook system.
- With QoS 2, and with QoS 1 from or to 100 clients, the port delivers fewer messages per second than mochi-mqtt. This comes from a limit: the port keeps at most 64 unacknowledged QoS 1/2 messages per client (`limits { maxInflight }`), mochi-mqtt up to 8192. With both set to 64 the port is about as fast or faster ("equal window" in the table).
- Messages behind that window wait in a queue of up to 1000, so a slow subscriber sees them late: about 70 ms at the median with QoS 2, where mochi-mqtt with the same window needs 2 ms and drops what does not fit. When the queue is full, the port drops and counts.
- From 100 clients to one, both brokers deliver only a few percent of what the publishers send, because the one subscriber cannot keep up.
- The port uses 2 to 11 MB more resident memory in many scenarios, and much less with retained messages and from 100 clients to one.
- Every connection has two goroutines and an outbound channel of 1024 packets. `Packet` is a sealed class, which is a Go interface, so a slot takes 16 bytes where mochi-mqtt's channel of pointers takes 8.
- Every received PUBLISH or acknowledgement allocates its body and a packet struct. A PUBLISH also allocates a message, one outgoing packet per subscriber and, with QoS 1 or 2, the acknowledgement and an in-flight entry.
- A delivery holds the session's lock.
- A walk over the retained messages sorts the children of each level.

## Licences

Own code under Apache 2.0, see [../LICENSE](../LICENSE). The port is derived from mochi-mqtt, whose licence is in [LICENSE-mochi-mqtt](LICENSE-mochi-mqtt).
