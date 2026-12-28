# NATS server acceptance data

Client sessions against a server of the NATS client protocol, with the answers of the original, [nats-server](https://github.com/nats-io/nats-server) v2.15.4.

The data covers the protocol operations and their errors, payload sizes from 0 bytes to above the 1 MiB limit, binary payloads, headers, Unicode subjects, a table of wildcard filters and subjects, queue groups, request and reply with and without responders, authentication and permissions, limits, keepalive, many clients, order per publisher, commands before CONNECT and malformed or cut off commands. Persistent streams are not part of the comparison.

`cases/raw/` holds protocol sessions, `cases/profiles/` the server settings some of them need, `tool/` the helper that plays them and runs the scenarios with the nats.go client. `cases/expected/` holds what the original answered. Every session and scenario was written for this comparison; no test data of the original is used.

## Run

    ./run.sh <server program>            # needs bash and Go; PORT=18270 by default
    ./run.sh <server program> headers    # single cases by name
    ./record.sh <nats-server program>    # records the expected results again

The program takes `-a <host>`, `-p <port>` and `--profile <name>` for the settings sets `limits`, `auth`, `token` and `keepalive`, which mirror `cases/profiles/<name>.conf`. nats-server is recognised by its `--version` and gets the configuration file.

## What is compared

The lines the server sends, with each message payload (length and SHA-256 above 300 bytes). Of `INFO` the fixed fields are compared, ids, versions, addresses and ports only for presence. Where the order is free (several subscriptions or clients) the lines are sorted or counted. Reply inboxes are shown as `<inbox>`.

## Known differences

`cases/documented.tsv` is empty: no difference that the port documents shows up in these cases. A difference listed there, with the answer of the port in `cases/expected/<case>.documented.txt`, would be printed as `documented`.
