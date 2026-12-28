#!/usr/bin/env bash
# Lines that are neither blank nor comment (the //line directives of the generated Go are comments), counted the same way on
# all three sides: the original Go, the Kotlin sources and the Go that gokt makes of them.
# Run scripts/fetch-reference.sh and `gokt build` first. Left out: tools/create-measurements and the tests.
set -euo pipefail
cd "$(dirname "$0")/.."
count() {
  cat /dev/null "$@" | awk '
    /^[[:space:]]*$/ { next }
    /^[[:space:]]*(\/\/|--)/ { next }
    /^[[:space:]]*\/\*/ { inblock = 1 }
    inblock { if ($0 ~ /\*\//) inblock = 0; next }
    { n++ } END { print n + 0 }'
}
row() { printf '%-28s %9s %9s %9s\n' "$@"; }
REF=reference/go-1brc
[ -d "$REF" ] || { echo "$REF missing: run scripts/fetch-reference.sh" >&2; exit 1; }
row file original Kotlin "Go"
tg=0; tk=0; tz=0
for r in main r1 r2 r3 r4 r5 r6 r7 r8 r9 r10 output; do
  K=${r^}
  g=0; [ "$r" = output ] || g=$(count "$REF/$r.go")
  k=$(count "src/main/kotlin/$K.kt"); z=$(count "gen/cmd/gokt1brc/$K.go")
  row "$r" "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
done
row total "$tg" "$tk" "$tz"
