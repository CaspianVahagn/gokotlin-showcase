#!/usr/bin/env bash
# record.sh <original program>: records the expected results from the original again.
here=$(cd "$(dirname "$0")" && pwd)
MODE=record exec "$here/run.sh" "$@"
