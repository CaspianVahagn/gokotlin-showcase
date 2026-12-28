#!/usr/bin/env bash
# Clones nats-server v2.15.4 and natscli v0.5.2 into reference/ (git-ignored, read-only) if they are missing, checks the commits,
# and builds build/nats-server and build/nats (the `nats` CLI with `nats bench`). Pinned 2026-12-23 (latest stable tags).
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p reference build
fetch() { # name url tag commit
  local dir=reference/$1
  if [ ! -d "$dir/.git" ]; then
    git clone --quiet --branch "$3" --depth 1 "$2" "$dir"
  fi
  local actual
  actual=$(git -C "$dir" rev-parse --short=7 HEAD)
  if [ "$actual" != "$4" ]; then
    echo "$dir is at $actual, expected $4 ($3)" >&2
    exit 1
  fi
  echo "$dir at $3 ($actual)"
}
fetch nats-server https://github.com/nats-io/nats-server v2.15.4 0045630
fetch natscli https://github.com/nats-io/natscli v0.5.2 9220732
if [ ! -x build/nats-server ] || [ reference/nats-server/.git/HEAD -nt build/nats-server ]; then
  (cd reference/nats-server && GOWORK=off CGO_ENABLED=0 go build -o ../../build/nats-server .)
fi
if [ ! -x build/nats ] || [ reference/natscli/.git/HEAD -nt build/nats ]; then
  (cd reference/natscli && GOWORK=off CGO_ENABLED=0 go build -o ../../build/nats ./nats)
fi
ls -l build/nats-server build/nats | awk '{printf "%-20s %10d bytes\n", $9, $5}'
