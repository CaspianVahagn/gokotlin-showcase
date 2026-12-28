#!/usr/bin/env bash
# usage: record.sh <goldmark program>: records the expected results of every case from the original again.
exec "$(dirname "$0")/run.sh" --record "$@"
