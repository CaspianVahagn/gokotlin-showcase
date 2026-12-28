#!/usr/bin/env bash
# Lines of code (non-blank, non-comment) of nats-gokt per area: Kotlin sources, Kotlin tests, the generated Go (without //line
# directives), and the nats-server files of the same features. nats-server's files do much more (clustering, JetStream, MQTT,
# accounts, TLS), so that column is an upper bound, not a like-for-like count. Output: results/loc.txt.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p results
[ -d gen ] || gokt build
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
K=src/main/kotlin/natsgokt
G=gen/natsgokt
R=reference/nats-server/server
row() { printf '%-12s %10s %10s %12s %14s\n' "$@"; }
{
  echo "# $(date -u +%FT%TZ) $(gokt --version 2>/dev/null | head -1) nats-server=v2.15.4 (non-blank, non-comment lines)"
  row area kotlin tests gen-go nats-server
  row protocol "$(count $K/protocol/*.kt)" "$(count src/test/kotlin/natsgokt/protocol/*.kt)" "$(count $G/protocol/*.go)" "$(count $R/parser.go)"
  row subjects "$(count $K/subject/*.kt)" "$(count src/test/kotlin/natsgokt/subject/*.kt)" "$(count $G/subject/*.go)" "$(count $R/sublist.go)"
  row server "$(count $(ls $K/server/*.kt | grep -v Monitor.kt))" "$(count src/test/kotlin/natsgokt/server/ProtocolTest.kt src/test/kotlin/natsgokt/server/HardeningTest.kt)" "$(count $(ls $G/server/*.go | grep -v Monitor.go))" "$(count $R/client.go $R/server.go)"
  row auth "$(count $K/auth/*.kt)" - "$(count $G/auth/*.go)" "$(count $R/auth.go)"
  row monitoring "$(count $K/server/Monitor.kt)" - "$(count $G/server/Monitor.go)" "$(count $R/monitor.go)"
  row streams "$(count $K/stream/*.kt)" "$(count src/test/kotlin/natsgokt/server/StreamTest.kt)" "$(count $G/stream/*.go)" "(JetStream: other design)"
  row config-dsl "$(count $K/config/*.kt $K/Main.kt $K/Profiles.kt)" "$(count src/test/kotlin/natsgokt/config/*.kt)" "$(count $G/config/*.go gen/cmd/natsgokt/*.go)" "$(count $R/opts.go)"
  row interop - "$(count src/test/kotlin/natsgokt/interop/*.kt)" - -
  row testkit - "$(count src/testFixtures/kotlin/natsgokt/*/*.kt)" "$(count $G/testkit/*.go)" -
  row total "$(count $(find $K -name '*.kt'))" "$(count $(find src/test src/testFixtures -name '*.kt'))" "$(count $(find gen -name '*.go' ! -name '*_test.go'))" -
  echo "tools (Go, not generated): parity $(count tools/parity/*.go), loadgen $(count tools/loadgen/*.go)"
} > results/loc.txt
cat results/loc.txt
