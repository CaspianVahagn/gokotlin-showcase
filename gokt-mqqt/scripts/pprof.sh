#!/usr/bin/env bash
# One profiled run per scenario and broker: a CPU profile (top 15) and the allocations per message, through net/http/pprof
# while tools/loadgen runs (gokt-mqqt --http --pprof, mochi-ref -pprof). The allocation count is the Mallocs of the broker's
# runtime before and after the run (connection setup and the profile requests included), divided by the messages delivered
# (sent for the publish-only scenario). Output: results/pprof-<broker>-<scenario>.txt. Needs build/ from scripts/build.sh.
#   scripts/pprof.sh                                        the default scenarios, both brokers, 5 s each
#   SECONDS_PROFILED=2 BROKERS=gokt scripts/pprof.sh pubsub-q1
#   GOKT_BIN=/tmp/old/gokt-mqqt OUT_PREFIX=/tmp/old/pprof BROKERS=gokt scripts/pprof.sh    another binary (before / after a change)
set -euo pipefail
cd "$(dirname "$0")/.."
PORT=${PORT:-11883}
HTTP=${HTTP:-18080}
SECS=${SECONDS_PROFILED:-5}
BROKERS=${BROKERS:-"gokt mochi"}
GOKT_BIN=${GOKT_BIN:-build/gokt-mqqt}
OUT_PREFIX=${OUT_PREFIX:-results/pprof}
source scripts/scenarios.sh
scenarios=("$@")
[ ${#scenarios[@]} -eq 0 ] && scenarios=(pub-q0 pubsub-q0 pubsub-q1 pubsub-q2 fanout-q0 fanin-q1 shared-q1)
for b in build/mochi-ref "$GOKT_BIN" build/loadgen; do [ -x "$b" ] || { echo "$b missing: run scripts/build.sh" >&2; exit 1; }; done
mkdir -p "$(dirname "$OUT_PREFIX")"
pid=""
cleanup() { [ -n "$pid" ] && kill "$pid" 2>/dev/null || true; }
trap cleanup EXIT
mallocs() { curl -s "http://127.0.0.1:$HTTP/debug/pprof/heap?debug=1" | sed -n 's/^# Mallocs = \([0-9]*\)/\1/p'; }
field() { tr ' ' '\n' <<< "$1" | sed -n "s/^$2=//p"; }

for s in "${scenarios[@]}"; do
  [ -n "${ARGS[$s]:-}" ] || { echo "unknown scenario $s (scripts/scenarios.sh)" >&2; exit 2; }
  for b in $BROKERS; do
    tmp=$(mktemp -d)
    case "$b" in
      gokt)  bin=$GOKT_BIN; $bin -p "$PORT" --sys-interval 0 --http "127.0.0.1:$HTTP" --pprof > "$tmp/log" 2>&1 & ;;
      mochi) bin=build/mochi-ref; $bin -p "$PORT" -pprof "127.0.0.1:$HTTP" > "$tmp/log" 2>&1 & ;;
      *) echo "unknown broker $b" >&2; exit 2 ;;
    esac
    pid=$!
    for _ in $(seq 100); do curl -s -o /dev/null "http://127.0.0.1:$HTTP/debug/pprof/" && break; sleep 0.05; done
    before=$(mallocs)
    curl -s -o "$tmp/cpu.pb.gz" "http://127.0.0.1:$HTTP/debug/pprof/profile?seconds=$SECS" &
    curl_pid=$!
    # shellcheck disable=SC2086
    line=$(build/loadgen -addr "127.0.0.1:$PORT" -duration "${SECS}s" ${ARGS[$s]})
    after=$(mallocs)
    wait "$curl_pid"
    kill -INT "$pid"; wait "$pid" 2>/dev/null || true; pid=""
    msgs=$(field "$line" received); [ "${msgs:-0}" -gt 0 ] || msgs=$(field "$line" sent)
    {
      echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) gokt=$(gokt --version 2>/dev/null | head -1) broker=$b scenario=$s cpu_profile=${SECS}s (smoke unless run on an idle machine)"
      echo "$line"
      echo "server_mallocs=$((after - before)) messages=$msgs mallocs_per_msg=$(awk -v d=$((after - before)) -v n="$msgs" 'BEGIN { printf "%.3f", (n > 0 ? d / n : 0) }')"
      go tool pprof -top -nodecount=15 "$bin" "$tmp/cpu.pb.gz" 2>/dev/null | sed -n '1,22p'
    } > "$OUT_PREFIX-$b-$s.txt"
    rm -rf "$tmp"
    sed -n 3p "$OUT_PREFIX-$b-$s.txt" | sed "s/^/$b $s: /"
  done
done
