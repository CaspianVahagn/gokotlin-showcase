#!/usr/bin/env bash
# Lines that are neither blank nor comment, per part: the Kotlin sources and the Go that gokt makes of them (without the
# //line directives). Run it after `gokt build`; after `gokt test` gen/ also holds the tests.
set -euo pipefail
cd "$(dirname "$0")/.."
count() {
  cat "$@" | awk '
    /^[[:space:]]*$/ { next }
    /^[[:space:]]*\/\// { next }
    /^[[:space:]]*\/\*/ { inblock = 1 }
    inblock { if ($0 ~ /\*\//) inblock = 0; next }
    { n++ } END { print n + 0 }'
}
go_files() { find "$@" -name '*.go' ! -name '*_test.go'; }
K=src/main/kotlin
row() { printf '%-22s %7s %7s\n' "$@"; }
row part kotlin go
row "geometry" "$(count $K/geometry/*.kt)" "$(count $(go_files gen/geometry))"
row "tracer" "$(count $K/tracer/*.kt)" "$(count $(go_files gen/tracer))"
row "scenes and main" "$(count $K/demo/*.kt)" "$(count $(go_files gen/cmd/demo))"
row "total" "$(count $(find $K -name '*.kt'))" "$(count $(go_files gen))"
row "tests" "$(count $(find src/test -name '*.kt'))" "-"
