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
row "app and views" "$(count $K/eva/*.kt)" "$(count $(go_files gen/cmd/eva))"
row "HUD toolkit" "$(count $K/eva/hud/*.kt)" "$(count $(go_files gen/eva/hud))"
row "disk scan" "$(count $K/eva/scan/*.kt)" "$(count $(go_files gen/eva/scan))"
row "system data" "$(count $K/eva/sys/*.kt)" "$(count $(go_files gen/eva/sys))"
row "settings and theme" "$(count $K/eva/settings/*.kt $K/eva/theme/*.kt)" "$(count $(go_files gen/eva/settings gen/eva/theme))"
row "total" "$(count $(find $K -name '*.kt'))" "$(count $(go_files gen))"
row "tests" "$(count $(find src/test -name '*.kt'))" "-"
