#!/usr/bin/env bash
# usage: record.sh <go-1brc program>: records the expected results of every case from the original again.
exec "$(dirname "$0")/run.sh" --record "$@"
