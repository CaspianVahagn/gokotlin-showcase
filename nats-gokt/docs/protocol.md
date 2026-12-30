# Structure, protocol coverage and streams

## How it works

| Part | Kotlin® | Notes |
|---|---|---|
| Parser | `protocol/Parser.kt` | streaming, works on the bytes of the read buffer; one reused op object per kind (sealed `ClientOp`); 0 allocations per op |
| Encoder | `protocol/Encoder.kt` | `ByteBuilder` extensions (`appendMsg`, `appendHMsg`); 0 allocations per message once the buffer grew |
| Subjects | `subject/Sublist.kt` | a trie with nats-server's match order, queue groups merged by name, `RWMutex`, a generation counter and a per-connection match cache |
| Connection | `server/Client.kt` | three goroutines per client: reader (parse, route), writer (one `write` per drained buffer), keeper (auth timeout, `PING`s) |
| Outbound | `server/Outbound.kt` | two buffers swapped under a lock; a one-slot wake channel kicked only on empty to non-empty, so messages that arrive during a write are coalesced into the next one; over 75 % of `maxPending` it puts up the stall gate that slows publishing clients down (`server/Stall.kt`) |
| Lifetime | `server/Server.kt` | one `group(ctx)` holds the accept loop and every client goroutine; `serve` returns when all of them ended (a leak test checks it) |
| Auth | `auth/` | users and tokens (constant-time compare), publish / subscribe allow + deny with wildcards (nats-server's "covers" rule) |
| Monitoring | `server/Monitor.kt` | `gokotlin.http` DSL; `/varz`, `/connz` (`?subs=1&offset=&limit=`), `/subsz` (`?subs=1`), `/healthz`, `/debug/pprof/` |
| Streams | `stream/` | SQLite (modernc.org/sqlite, pure Go) in WAL mode; one writer goroutine batches inserts into transactions with one prepared statement each; a consumer reads a run of sequences with one query |

Concurrency is written with the Go primitives (`go { }`, `Chan`, `select`, `group(ctx)`, `withLock`, atomics).

**Queue groups** pick one member at random per message (`math/rand/v2` `IntN`; nats-server picks at random too), the next member when the picked
one is closed or at its `UNSUB` max.

## Protocol coverage

| Feature | State |
|---|---|
| `INFO`, `CONNECT` (verbose, pedantic, echo, headers, no_responders, protocol 0/1, name, lang, version) | as nats-server |
| `PUB`, `HPUB`, `SUB` (queue groups), `UNSUB` with max, `PING` / `PONG`, `MSG` / `HMSG` | as nats-server |
| Async `INFO` after the first `PING` (protocol 1), lame-duck `INFO` on shutdown | as nats-server (ldm on SIGINT, see below) |
| `-ERR` texts and which errors close the connection | as nats-server (transcripts byte-compared, `scripts/parity.sh`) |
| No responders (`HMSG ... NATS/1.0 503`) | as nats-server |
| Limits: max payload, max control line, max connections, max subscriptions | as nats-server |
| Slow consumer (max pending bytes, write deadline) | as nats-server: cut off without `-ERR`, counted in `/varz` |
| Auth: user / password, token, auth timeout, permissions | as nats-server for plain passwords and subject rules |
| Keepalive (`ping_interval`, `ping_max`, `-ERR 'Stale Connection'`) | as nats-server |
| TLS, NKeys / JWT, accounts, clustering, gateways, leaf nodes, JetStream, MQTT, websockets | not implemented |

## Streams

Small durable streams of their own design (not JetStream), on request/reply. Durations are nanoseconds.

| Subject | Body | Answer |
|---|---|---|
| `$GS.STREAM.CREATE.<stream>` | `{"subjects":["orders.>"],"max_age":0,"max_msgs":0,"max_bytes":0}` | stream info, or `{"error":"..."}` |
| `$GS.STREAM.INFO.<stream>` / `DELETE` | - | `{"name":..,"messages":..,"bytes":..,"first_seq":..,"last_seq":..,"consumers":[..]}` / `{"deleted":true}` |
| `$GS.CONSUMER.CREATE.<stream>.<consumer>` | `{"deliver_subject":"","ack_wait":30000000000,"max_deliver":5,"max_in_flight":256,"start":"all"}` | consumer info |
| `$GS.CONSUMER.INFO.<stream>.<consumer>` / `DELETE` | - | `{"next_seq":..,"ack_floor":..,"in_flight":..}` / `{"deleted":true}` |
| `$GS.CONSUMER.NEXT.<stream>.<consumer>` | `{"batch":10}` | up to `batch` messages to the reply subject; none: `HMSG` status `404 No Messages` |
| a publish to a captured subject with a reply subject | the message | `{"stream":"orders","seq":42}` after the commit |
| `$GS.ACK.<stream>.<consumer>.<seq>.<delivery>` (the reply subject of every delivered message) | `+ACK` or empty, `-NAK`, `+TERM` | an empty message if the ack has a reply |

`start`: `all`, `new`, `seq:<n>`, `time:<unix nanos>`. A push consumer (`deliver_subject`) delivers as messages arrive, while
someone subscribes to that subject. Consumers hand out committed messages only, at most `max_in_flight` unacknowledged. An ack
wait that passes, or a `-NAK`, hands a message out again, up to `max_deliver` times. Positions and acks are stored: after a
restart every message handed out and not acknowledged is delivered again. Retention: `max_msgs`, `max_bytes` (oldest first),
`max_age`. Streams declared in the DSL are created at start when the file does not have them yet.
