# Result

Original: https://github.com/nats-io/nats-server, tag v2.15.4, commit 0045630.

| group | cases |
|---|---:|
| protocol sessions: connect, pub/sub, queue groups, headers, no responders, subjects, payloads, permissions, limits, keepalive | 44 |
| hostile sessions: one broken, cut off or misplaced command each | 43 |
| scenarios with nats.go | 16 |
| total | 103 |

| program | equal to the original | documented difference | failed |
|---|---:|---:|---:|
| original | 103 | 0 | 0 |
| port | 103 | 0 | 0 |

Not covered: persistent streams, the monitoring endpoints, slow consumers, lame duck shutdown, TLS, accounts, clustering.
