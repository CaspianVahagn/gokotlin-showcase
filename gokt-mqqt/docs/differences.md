# Differences to mochi-mqtt

`scripts/parity.sh` plays every session of `tools/sessions/` against both brokers and compares what they send byte for byte; `acceptance/run.sh` compares a larger set of sessions and client scenarios with recorded answers of mochi-mqtt, and `acceptance/cases/documented.tsv` lists every case that differs.
These differ on purpose; gokt-mqqt follows the text of the specification (`tools/sessions/known-differences.tsv`):

| session | clause | mochi-mqtt | gokt-mqqt |
|---|---|---|---|
| connect-bad-level | [MQTT-3.1.2-2] | accepts protocol level 3 (MQTT 3.1) and answers this CONNECT with 0x82, a 5.0 reason code | CONNACK 0x01 (unacceptable protocol version) |
| connect-empty-id-persistent | [MQTT-3.1.3-8] | CONNACK 0x80, which is no 3.1.1 return code | CONNACK 0x02 (identifier rejected) |
| persistent-resume | [MQTT-3.3.1-1] | sets DUP on the first delivery of a message queued while the client was offline | DUP only on a re-delivery |
| takeover | 3.14 (3.1.1) | sends DISCONNECT to the old 3.1.1 connection | closes it: in 3.1.1 DISCONNECT goes from client to server only |
| connect-v5 | 3.2.2.3.8 | no Topic Alias Maximum in CONNACK (0: clients may not use aliases, [MQTT-3.3.2-9]), but accepts aliases | announces 65535 and accepts aliases up to it |
| v5-puback-user-properties | 3.4.2.1 | echoes the user properties of a QoS 1 PUBLISH in the PUBACK, with reason 0x01 (not a PUBACK reason code) | PUBACK 0x00 without properties |

Behaviour that differs without showing in a session:

- **Message expiry.** mochi-mqtt gives every message without a Message Expiry Interval its `MaximumMessageExpiryInterval`
  (one day) and sends that expiry to 5.0 subscribers; gokt-mqqt forwards no expiry (3.3.2.3.3: absent means the message
  does not expire). `scripts/parity.sh` runs mochi-ref with `-max-message-expiry 0` so the 5.0 sessions compare the rest.

- **Shared subscriptions**: gokt-mqqt hands messages to the members of a group in turn (round robin, an atomic counter per
  group); mochi-mqtt takes the first member of a Go map iteration, which is random. Both satisfy MQTT 5 section 4.8.2.
- **Invalid topic names in PUBLISH** (`a/+`): gokt-mqqt closes the connection ([MQTT-3.3.2-2] makes it a protocol violation);
  mochi-mqtt drops the message silently.
- **Publishing to `$SYS...`** (any case): both drop it (4.7.2, non-normative); gokt-mqqt still acknowledges a QoS 1/2 PUBLISH so
  that the client's flow completes, mochi-mqtt sends no PUBACK / PUBREC. Every other `$` topic is delivered and retained.
- **Wildcards and `$` topics** ([MQTT-4.7.2-1]): a filter that starts with a wildcard matches no `$` topic. mochi-mqtt still
  delivers such a topic to a shared subscription like `$share/g/#`, and sends a retained `$` message (outside `$SYS`) to a new
  subscriber of `#` or `+/x`.
- **Will on takeover**: both publish the will of a connection that is taken over (its network connection closed without DISCONNECT, 3.1.2.5).
- **Invalid topic filters** ([MQTT-4.7.1-2], [MQTT-4.7.1-3], [MQTT-4.8.2-1]): `a#`, `a+` and `$share//x` get SUBACK 0x80;
  mochi-mqtt grants them.
- **CONNECT that breaks a rule** ([MQTT-3.1.2-13], [MQTT-3.1.2-22], bytes after the last field): closed; mochi-mqtt accepts it.
- **Refused CONNECT**: with the reserved flag set, will QoS 3 or will retain without a will ([MQTT-3.1.2-3], [MQTT-3.1.2-14],
  [MQTT-3.1.2-15]) both refuse, mochi-mqtt after a CONNACK 0x82, gokt-mqqt without a CONNACK. An unknown protocol name gets
  0x01 from gokt-mqqt and 0x82 from mochi-mqtt.
- **Packets with a wrong length** (a 3.1.1 PUBREC or a PINGREQ with a byte too many): closed; mochi-mqtt answers them.
- **MQTT 5.0 protocol errors**: for an unset topic alias, a property given twice, reserved subscription option bits and a
  subscription identifier 0, gokt-mqqt sends DISCONNECT and closes, mochi-mqtt goes on. For QoS 3 in a subscription, an unknown
  property and a property block longer than the packet both close, gokt-mqqt after a DISCONNECT.
- **Second CONNECT**: both send DISCONNECT 0x82 and close; the reason strings differ.
- **Empty will payload**: gokt-mqqt accepts it and publishes the will; mochi-mqtt refuses the CONNECT.

## The reference broker of the comparison

`tools/mochi-ref` is a small program on the mochi-mqtt module (the version in its `go.mod`), with the packet size, client and write queue limits and the authentication setup of this port. The limit of unacknowledged messages stays at the default of mochi-mqtt (8192; the port has 64, `limits { maxInflight }`), which raises the delivery rate of mochi-mqtt where a subscriber is slow.

- **mochi-mqtt's store in the comparison.** mochi-mqtt has no SQLite hook; `tools/mochi-ref -store` uses its bolt hook (an
  embedded single-file store). Two things make that comparable: (1) mochi-mqtt v2.7.9's bolt hook stores an in-flight message
  without its packet id, so after a restart every message loaded with id 0, they overwrote each other and the persistent
  scenario drained 0 of 1000; `tools/mochi-ref` wraps the hook and reads the id back from the storage key (the badger and
  pebble hooks store it), and drains 1000 of 1000. (2) bolt fsyncs every write by default; mochi-ref runs it with `NoSync`
  (the write reaches the OS, like SQLite with `synchronous=NORMAL`: both survive a crash of the process, not a power loss),
  `-store-fsync` for bolt's default. mochi-mqtt writes each message synchronously in its publish path, gokt-mqqt batches.
