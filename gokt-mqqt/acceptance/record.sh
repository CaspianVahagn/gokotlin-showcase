#!/usr/bin/env bash
# record.sh <original broker program>: records the expected result of every case from the original again (cases/expected).
# The program is the wrapper around mochi-mqtt/server that takes -p, -auth and -max-message-expiry.
set -u
here=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 1 ] || { echo "usage: record.sh <original broker program>" >&2; exit 2; }
RECORD=1 "$here/run.sh" "$@"
