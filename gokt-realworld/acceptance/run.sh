#!/usr/bin/env bash
# run.sh <program>: every case against the program, compared with the recorded results.
# Environment: ONLY=<regexp> selects cases, OUT=<dir> keeps the actual transcripts.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
mode=${MODE:-run}
[ $# -eq 1 ] || { echo "usage: $0 <program>" >&2; exit 2; }
for c in go sqlite3; do command -v "$c" > /dev/null || { echo "$c is needed" >&2; exit 2; }; done
bin=$(mktemp -d)
trap 'rm -rf "$bin"' EXIT
(cd "$here/tool" && GOWORK=off GOFLAGS= go build -o "$bin/tool" .)
"$bin/tool" "$mode" "$1" "$here/cases" < /dev/null
