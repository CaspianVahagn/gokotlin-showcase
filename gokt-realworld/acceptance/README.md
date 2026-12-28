# Acceptance data: Conduit API

Request scenarios for the RealWorld "Conduit" JSON API with SQLite and JWT, recorded from the original Go program [raeperd/realworld.go](https://github.com/raeperd/realworld.go). Each case starts a fresh server, sends its requests and compares the status, headers, body, exit code, server log and the database content.

## What is covered

- `story`: registering, profiles, following, writing, editing, tagging, favouriting, commenting, deleting, feeds, and lists with every filter and many values of limit and offset.
- `accounts`: validation, duplicate names and addresses, profile updates, follows.
- `hostile`: bad tokens, other people's articles, unknown slugs and ids, broken and wrongly typed JSON, odd numbers, Unicode, quotes, SQL-looking text, very long texts.
- `protocol`: every method on every route, odd paths, other content types, cut off and chunked bodies, malformed HTTP, debug pages.
- `clients`: twenty clients at once, then the final state.
- `cli`: flags, busy port, database files, other secrets, SIGINT.

## Running it

    ./run.sh <program>       # compare a program that takes -port, -jwt-secret and -db
    ./record.sh <original>   # record the expected results again

Needs Linux or macOS, bash, Go and `sqlite3`. Uses ports 18200 to 18247 (`PORT_BASE` moves them). `ONLY=<regexp>` selects cases, `OUT=<dir>` keeps the actual transcripts, `JOBS` sets how many cases run at once. A run takes about 25 seconds. The request inputs are in `cases/*/*.json`, the expected transcripts beside them.

## Normalised

Tokens are replaced by their checked content: header, claim names, user, lifetime and signature. Times keep their shape only, plus whether `updatedAt` is after `createdAt`. Health values (uptime, version, revision) and log times, latencies, addresses, ports and stack traces are masked. Debug page bodies are not compared. Large bodies are kept as length and SHA-256. In concurrent cases ids are masked and the order of the log lines and of some lists is ignored.

## Known differences of the port

- `{"user": 5}` and other JSON values where the object `user` belongs: both answer 400, and the message names the Go type of the field. That is an anonymous struct in the original and a named class in the port. `hostile/wrong-type-of-the-user` prints it as `documented`; `STRICT=1` turns it into a failure, which is how the original is checked.
