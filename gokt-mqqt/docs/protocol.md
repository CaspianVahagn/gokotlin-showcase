# Structure, protocol coverage and storage

## How it works

| Part | Kotlin® | Notes |
|---|---|---|
| Codec | `codec/` | a sealed `Packet` hierarchy (15 types, a nested sealed `Ack`), `when` dispatch, enums for QoS / reason codes / properties, a value class `PacketId`; `ByteCursor` / `ByteBuilder` extensions; topics are views of the packet body (`unsafeString`, no copy) |
| Topics | `topic/` | a subscription trie (`RWMutex`, publishers match in parallel), share groups round robin, a retained-message tree; `TopicName` value class |
| Session | `session/` | in-flight window, offline queue, QoS 2 ids, packet ids; one `Mutex` per session; a `Journal` that the store implements |
| Connection | `broker/Connection.kt` | a reader goroutine (decode, handle) and a writer goroutine (batches what is queued into one `write`), a bounded `Chan<Packet?>` between them: `offer` never blocks a publisher, `reply` waits (only the client's own reader) |
| Broker | `broker/Broker.kt` | client and session tables, CONNECT / takeover, routing, retained, wills (with 5.0 delay), session expiry; one `group(ctx)` holds every goroutine, `serve` returns when all ended |
| Store | `store/` | `MemoryStore` and `SqliteStore` behind one interface and one contract test; SQLite: one writer goroutine, batched transactions, group commit for the acks |
| HTTP | `broker/Http.kt` | `/stats` (JSON) and `net/http/pprof` with the `gokotlin.http` DSL |

Concurrency is written with the Go primitives (`go { }`, `Chan`, `select`, `group(ctx)`, `withLock` / `withRLock`, atomics, `context`).

## Protocol coverage

| Area | MQTT 3.1.1 | MQTT 5.0 |
|---|---|---|
| Packets | all 14, fixed header flags checked, remaining length up to 4 bytes, malformed packet = close | all 15 incl. AUTH (decoded; enhanced authentication is refused with CONNACK 0x8C) |
| CONNECT | return codes 0x01..0x05, empty client id with clean session (assigned id), takeover [MQTT-3.1.4-3], keep-alive x 1.5, connect timeout, max clients | reason codes, Assigned Client Identifier, Server Keep Alive, Receive Maximum, Topic Alias Maximum, Retain Available, Maximum Packet Size of the client, Request Problem Information |
| PUBLISH | QoS 0/1/2 both directions, DUP on resend, retained (set / clear / deliver on subscribe), `$`-topics not matched by wildcards, no publishing to `$SYS` | properties forwarded (payload format, content type, response topic, correlation data, user properties), Message Expiry (remaining seconds forwarded, expired not delivered), topic aliases in and out, subscription identifiers |
| SUBSCRIBE | `+` / `#`, granted QoS = requested, overlapping subscriptions delivered once at the highest QoS, shared subscriptions `$share/<group>/<filter>` (accepted on 3.1.1 too, as mochi-mqtt does) | no local, retain as published, retain handling 0/1/2, reason codes in SUBACK / UNSUBACK |
| Sessions | clean session, persistent sessions (subscriptions, in flight, offline queue) in memory or SQLite, resend on reconnect | Session Expiry (also changed at DISCONNECT), clean start |
| Will | on every close without DISCONNECT (incl. takeover and shutdown) | Will Delay Interval, DISCONNECT 0x04 (with will) |
| Server | in-flight window, max packet size, slow-subscriber policy, auth + ACL, `$SYS/broker/...`, `/stats`, graceful shutdown | server DISCONNECT with reason (0x8B shutdown, 0x97 quota, 0x8E takeover ...) |
| Not supported | MQTT 3.1 (level 3), TLS and WebSocket listeners (an embedding program can hand any `net.Conn` to `Broker.accept`), bridging, clustering | enhanced authentication (AUTH), Request / Response Information, Server Reference; a message that matches several subscriptions of one client carries one subscription identifier, not all ([MQTT-3.3.4-3]) |

## Limits, slow subscribers, shutdown

- **Slow subscribers.** Every connection has a bounded outbound queue (`limits { outboundQueue = 1024 }`). A message for a
  client whose queue is full never blocks the publisher: with `onFullQueue = DropQos0ThenDisconnect` (default) a QoS 0
  message is dropped and a QoS 1/2 message disconnects the client (its session keeps the message in flight for the resend);
  `Drop` never disconnects, `Disconnect` disconnects on any full queue. Replies to the client's own packets (PUBACK, SUBACK,
  PINGRESP) wait for room instead: they slow down only that client's reader. `$SYS/broker/messages/dropped` and
  `/stats` count both.
- **In flight and queued.** At most `maxInflight` QoS 1/2 messages per session wait for an ack, the rest are queued. The queue
  holds `offlineQueue` messages, for an offline persistent session and for an online one whose window is full: the oldest are
  kept, later ones are dropped and counted (`messagesDropped`), although their publisher got its ack. QoS 0 is not queued.
- **Shutdown.** SIGINT / SIGTERM (or the end of the context given to `Broker.serve`) closes the listeners, sends 5.0 clients
  DISCONNECT 0x8B (server shutting down), closes 3.1.1 clients and waits for every connection goroutine. **Wills are
  published on shutdown**: the server closed the network connection without a DISCONNECT from the client, which is a case of
  [MQTT-3.1.2-8] (5.0 section 3.1.2.5 lists it explicitly); mochi-mqtt does the same. While the clients are closed one after
  the other, few receive a live will; a retained will (a device's "offline" status) is kept, and with the SQLite store it
  survives the restart.
- **Hooks** run on the connection goroutine of the client (`onConnect`, `onPublish(filter("sensors/#"))`, `onSubscribe`,
  `onDisconnect`); an exception of a hook is counted (`hookFailures` in `/stats`) and does not end the connection. A slow
  hook slows down that client only.

## Storage and durability

- **Store.** Without `--store` everything is in memory (`MemoryStore`); `store(sqlite("data/mqtt.db")) { sessionExpiry = 7.days }`
  or `--store data/mqtt.db` keeps persistent sessions (subscriptions, QoS 1/2 messages in flight in both directions, the
  offline queue) and retained messages in SQLite (`modernc.org/sqlite`, pure Go, `CGO_ENABLED=0`, WAL, `PRAGMA user_version`
  migrations). Both stores implement one interface and pass one contract test; a restart resumes sessions, resends
  unacknowledged messages with DUP and brings the retained messages back. Sessions that end with their connection (3.1.1
  clean session, 5.0 without Session Expiry) are never written.
- **Durability: an acknowledged message is committed.** One writer goroutine commits the queued changes in batched
  transactions (WAL, `synchronous=NORMAL`). A QoS 1/2 PUBLISH whose message the store keeps (retained, queued for an offline
  persistent session, in flight to a persistent session) is acknowledged after the commit of the batch that holds it
  (`store { ackAfterCommit = true }`, the default): the publisher's reader waits on its own reusable channel, and after each
  commit the writer releases every connection whose wait was in that batch (group commit). So a crash of the process does
  not lose an acknowledged message; `synchronous=NORMAL` does not fsync every commit, so a power loss still can. A failed
  commit is not acknowledged: the connection is closed (5.0: DISCONNECT 0x80) and the client sends the message again.
  Messages the store does not keep (only clean subscribers, no subscriber), QoS 0 and the memory store do not wait.
  A failure in any batch since the publisher's first write of that PUBLISH counts, because the writer may have committed the
  write before the wait reaches it. The writer owns one connection with its statements (`BEGIN` / `COMMIT` included) compiled
  once. The cost is one commit per such message and publisher (scenario `persistent`, a publisher that waits for each
  PUBACK); `ackAfterCommit = false` acknowledges at once (faster, and a crash loses the last acknowledged messages).
  Online subscribers get a message before its commit, so after a crash in that window the
  publisher (which got no ack) sends it again and a QoS 2 message can reach them twice.
