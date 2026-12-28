#!/usr/bin/env bash
# record.sh <nats-server program>: records the expected result of every case from the original again (cases/expected).
set -u
here=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 1 ] || { echo "usage: record.sh <nats-server program>" >&2; exit 2; }
RECORD=1 "$here/run.sh" "$@"
