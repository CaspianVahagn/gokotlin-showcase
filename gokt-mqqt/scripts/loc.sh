#!/usr/bin/env bash
# Lines of code (non-blank, non-comment) of gokt-mqqt per area: Kotlin sources, Kotlin tests, the generated Go (without the
# //line directives and comments), and the mochi-mqtt v2.7.9 files of the same area with their tests. The match is approximate:
# mochi-mqtt's files also hold features gokt-mqqt does not have (WebSocket and Unix socket listeners, the hook system with ~40
# events, MQTT 3.1), and its storage column counts the shared model plus the bolt backend that tools/mochi-ref uses (mochi-mqtt
# has no SQLite backend; badger, pebble and redis are left out). packets/tpackets.go (a table of test packets) counts as a test.
# gen-go is the Go of `gokt build` (the program; `gokt test` adds the test packages, which are not counted).
# Output: results/loc.txt. Needs reference/ (scripts/fetch-reference.sh).
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p results
gokt build > /dev/null # a no-op when gen/ is current; removes the _test.go files and test packages of a `gokt test`
[ -d reference/mochi-mqtt ] || scripts/fetch-reference.sh
count() { # files... : non-blank lines that are not comments or //line directives
  [ $# -eq 0 ] && { echo 0; return; }
  cat "$@" 2>/dev/null | awk '
    /^[[:space:]]*$/ { next }
    /^[[:space:]]*\/\// { next }
    /^[[:space:]]*\/\*/ { inblock = 1 }
    inblock { if ($0 ~ /\*\//) inblock = 0; next }
    /^[[:space:]]*\*/ { next }
    { n++ } END { print n + 0 }'
}
go_files() { ls "$@" 2>/dev/null | grep -v '_test\.go$' || true; } # generated or reference Go without tests
K=src/main/kotlin/mqqt
T=src/test/kotlin/mqqt
G=gen/mqqt
M=reference/mochi-mqtt
row() { printf '%-10s %8s %8s %8s %8s %12s\n' "$@"; }
{
  echo "# $(date -u +%FT%TZ) $(go version) gokt=$(gokt --version 2>/dev/null | head -1) mochi-mqtt=v2.7.9 (non-blank, non-comment lines; the mapping is approximate, see scripts/loc.sh)"
  row area kotlin tests gen-go mochi mochi-tests
  row codec "$(count $K/codec/*.kt)" "$(count $T/codec/*.kt)" "$(count $(go_files $G/codec/*.go))" \
    "$(count $(go_files $M/packets/*.go | grep -v tpackets.go))" "$(count $M/packets/*_test.go $M/packets/tpackets.go)"
  row topics "$(count $K/topic/*.kt)" "$(count $T/topic/*.kt)" "$(count $(go_files $G/topic/*.go))" "$(count $M/topics.go)" "$(count $M/topics_test.go)"
  row session "$(count $K/session/*.kt)" - "$(count $(go_files $G/session/*.go))" "$(count $M/clients.go $M/inflight.go)" "$(count $M/clients_test.go $M/inflight_test.go)"
  row broker "$(count $(ls $K/broker/*.kt | grep -v Stores.kt))" "$(count $T/broker/*.kt)" "$(count $(go_files $G/broker/*.go | grep -v Stores.go))" \
    "$(count $M/server.go $M/hooks.go $M/listeners/listeners.go $M/listeners/tcp.go $M/listeners/http_sysinfo.go $M/system/system.go)" \
    "$(count $M/server_test.go $M/hooks_test.go $M/listeners/listeners_test.go $M/listeners/tcp_test.go $M/listeners/http_sysinfo_test.go $M/system/system_test.go)"
  row auth-acl "$(count $K/auth/*.kt)" "$(count $T/auth/AclTest.kt)" "$(count $(go_files $G/auth/*.go))" "$(count $(go_files $M/hooks/auth/*.go))" "$(count $M/hooks/auth/*_test.go)"
  row store "$(count $K/store/*.kt $K/broker/Stores.kt)" "$(count $T/store/*.kt)" "$(count $(go_files $G/store/*.go) $G/broker/Stores.go)" \
    "$(count $M/hooks/storage/storage.go $M/hooks/storage/bolt/bolt.go)" "$(count $M/hooks/storage/storage_test.go $M/hooks/storage/bolt/bolt_test.go)"
  row config "$(count $K/config/*.kt src/main/kotlin/Main.kt)" "$(count $T/config/ConfigTest.kt)" "$(count $(go_files $G/config/*.go) gen/cmd/goktmqqt/*.go)" "$(count $M/config/config.go)" "$(count $M/config/config_test.go)"
  row testkit - "$(count $(find src/testFixtures $T/testkit -name '*.kt'))" - - -
  row total "$(count $(find src/main -name '*.kt'))" "$(count $(find src/test src/testFixtures -name '*.kt'))" "$(count $(find gen -name '*.go' ! -name '*_test.go'))" - -
  echo "tools (Go, not generated): loadgen $(count tools/loadgen/*.go), sessionrun $(count tools/sessionrun/*.go), mochi-ref $(count tools/mochi-ref/*.go); parity sessions $(ls tools/sessions/*.mqs | wc -l) files, $(count tools/sessions/*.mqs) lines"
} > results/loc.txt
cat results/loc.txt
