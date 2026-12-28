# Result

Original: https://github.com/mochi-mqtt/server, tag v2.7.9, commit 5b7f94bde4072edf6db62b69345f9454cae4936f, built with `tools/mochi-ref`.

| group | cases |
|---|---:|
| protocol sessions: connect, authentication, QoS flows, retained, wills, shared subscriptions, `$` topics, 5.0 features | 55 |
| hostile sessions: broken and cut off packets, wrong lengths and properties, packets before CONNECT | 63 |
| scenarios with paho.mqtt.golang (3.1.1) | 18 |
| scenarios with paho.golang (5.0) | 7 |
| total | 143 |

| program | equal to the original | documented difference | failed |
|---|---:|---:|---:|
| original | 143 | 0 | 0 |
| port | 111 | 32 | 0 |

The 32 documented differences are listed with their reason in `cases/documented.tsv`:

| group | cases |
|---|---:|
| connect, sessions and acknowledgements (CONNACK codes and properties, DUP, takeover, PUBACK) | 8 |
| invalid topic filters are refused | 3 |
| CONNECT, fixed header and length checks | 9 |
| 5.0 protocol errors and reason strings | 8 |
| will with an empty payload | 1 |
| `$` topics: wildcards at the first level, PUBACK for `$SYS` | 3 |

Not covered: TLS and WebSocket listeners, persistence across a broker restart, the HTTP statistics, `$SYS` topic values, limits on the number of clients and queued messages, slow subscribers, enhanced authentication.
