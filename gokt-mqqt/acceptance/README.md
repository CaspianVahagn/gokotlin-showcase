# MQTT broker acceptance data

Client sessions against an MQTT 3.1.1 / 5 broker, with the answers of the original broker, [mochi-mqtt/server](https://github.com/mochi-mqtt/server) v2.7.9.

The data covers connect and authentication, payload sizes from 0 bytes to the 256 KiB packet limit, binary payloads, Unicode topics, a table of wildcard filters and topics, QoS 0, 1 and 2, session resume and expiry, retained messages, wills, shared subscriptions, request and reply, 5.0 properties and options, many clients, order per publisher, and malformed or cut off packets.

`cases/raw/` holds byte level sessions, `tool/` the helper that plays them and runs the scenarios with the paho.mqtt.golang and paho.golang clients. `cases/expected/` holds what the original answered. Every session and scenario was written for this comparison; no test data of the original is used.

## Run

    ./run.sh <broker program>          # needs bash and Go; PORT=18250 by default
    ./run.sh <broker program> wills    # single cases by name
    ./record.sh <original program>     # records the expected results again

The program takes `-p <port>`, `--sys-interval 0` and `--parity-auth` (user alice with password secret, no anonymous clients). The original is [tools/mochi-ref](../tools/mochi-ref/main.go), a small program on the mochi-mqtt module, with `-p`, `-auth`, `-max-message-expiry 0`, a maximum packet size of 256 KiB and 1024 pending writes per client.

## What is compared

Raw sessions are compared byte for byte. A packet longer than 200 bytes is shown as its first 16 bytes, length and SHA-256. Scenarios print what each client received. Where the order is free (several publishers, retained messages, shared subscriptions, messages queued for an offline client) the lines are sorted or counted. Client ids the broker assigns are only checked for presence.

## Known differences

`cases/documented.tsv` lists the differences that are on purpose, each with its reason and, where one applies, the clause of the MQTT standard. `cases/expected/<case>.documented.txt` holds the exact answer of the port. `run.sh` prints these cases as `documented` and counts them as passed; any other answer fails.

In short: the port refuses some topic filters and packets that the original accepts, answers 5.0 protocol errors with a DISCONNECT where the original goes on or closes silently, accepts an empty will payload, matches no `$` topic with a filter that starts with a wildcard (also for shared subscriptions and retained messages), and differs in a few CONNACK and acknowledgement fields.
