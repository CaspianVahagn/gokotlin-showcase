# Parity sessions

One scripted MQTT session per `.mqs` file. `scripts/parity.sh` plays each one with `tools/sessionrun` against a fresh
`mochi-ref` and a fresh `gokt-mqqt` and compares the two transcripts (what the broker sent, connection closes, silences)
byte for byte. `expect` lines are assertions on top: a session whose `expect` fails on either broker is reported too.

| line | meaning |
|---|---|
| `open c1` | open a TCP connection named `c1` |
| `send c1 <bytes>` | send bytes |
| `expect c1 <bytes>` | read one packet, compare with the pattern (`??` = any byte, shown as `??` in the transcript) |
| `recv c1` | read one packet into the transcript, no check |
| `silent c1 300ms` | nothing arrives for that long |
| `closed c1` | the broker closes the connection within 3 s (a DISCONNECT before the close is recorded) |
| `close c1` | close the connection from the client side (no DISCONNECT: the will fires) |
| `sleep 1500ms` | wait; only for timing that is part of the protocol (keep-alive, will delay) |
| `profile auth` | broker profile for `scripts/parity.sh`: `auth` = user `alice` / `secret`, no anonymous clients |

Byte notation: hex pairs (`10 02`, `003c`), `"raw text"`, `s"text"` (two-byte length + UTF-8, an MQTT string), and
`[ ... ]`, which becomes the remaining-length varint of its content followed by the content, so a CONNECT is

```
send c1 10 [ s"MQTT" 04 02 003c s"c1" ]
```

`#` starts a comment (at the start of a line, or after a space). Volatile fields (an assigned client id, a server-chosen
packet id) are `??` in the `expect` pattern.
