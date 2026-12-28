# Differences to nats-server

On the acceptance data (`acceptance/`) the port gives the same answers as nats-server in every case. The differences below are outside those cases.

- Lame duck: nats-server enters it on SIGUSR2 and closes clients over `lame_duck_duration`; nats-gokt sends the `ldm` INFO on
  SIGINT / SIGTERM and drains at once.
- Permissions: no queue-scoped allow entries (`"foo q"`), no `allow_responses`; passwords are compared as plain text (no bcrypt).
- nats-server repeats the pedantic `-ERR 'Invalid Publish Subject'` when a `PUB` payload arrives in a later TCP read than its line
  (it parses the arguments again); nats-gokt sends it once. The parity session sends such a `PUB` in one write.
- Monitoring JSON is a subset of nats-server's fields (same names).
- Streams: delivery counts and ack deadlines are in memory (after a restart `max_deliver` starts over); a delivered message has
  its payload and stored header block but not its original subject.
- A keepalive goroutine per client where nats-server uses timers: three goroutines per connection.
- Stall gate (a producer waits 2 ms, 5 ms at the limit, 10 ms in total per read for a subscriber over 75 % of `maxPending`):
  nats-server counts the bytes until they are written, nats-gokt the bytes not yet taken by the writer (what its limit checks),
  so up to one more buffer can be in a write. The server's own publishers (PubAcks, stream deliveries) never wait; `/varz` has
  `stalled_clients`, `/connz` has no per-connection `stalls`. Off with `slowConsumer { noFastProducerStall = true }`.
