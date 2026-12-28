#!/usr/bin/env bash
# One profiled smoke run per scenario of nats-gokt: CPU (top 15) and allocations per message, through net/http/pprof on the
# monitoring port while tools/loadgen runs. Output: results/pprof-<scenario>.txt.
#   scripts/pprof.sh                  pubsub fanout queue reqrep stream, 5 s CPU profile each
#   SECONDS_PROFILED=2 scripts/pprof.sh pubsub
set -euo pipefail
cd "$(dirname "$0")/.."
PORT=${PORT:-14222}
HTTP=${HTTP:-18222}
SECS=${SECONDS_PROFILED:-5}
scenarios=("$@")
[ ${#scenarios[@]} -eq 0 ] && scenarios=(pubsub fanout queue reqrep stream)
go build -o build/loadgen ./tools/loadgen
mkdir -p results
pid=""
cleanup() { [ -n "$pid" ] && kill "$pid" 2>/dev/null || true; }
trap cleanup EXIT
mallocs() { curl -s "http://127.0.0.1:$HTTP/debug/pprof/heap?debug=1" | sed -n 's/^# Mallocs = \([0-9]*\)/\1/p'; }
for s in "${scenarios[@]}"; do
  db=$(mktemp -d)
  build/nats-gokt -a 127.0.0.1 -p "$PORT" --http "$HTTP" --store "$db/p.db" > /dev/null 2>&1 &
  pid=$!
  for _ in $(seq 100); do curl -s "http://127.0.0.1:$HTTP/healthz" > /dev/null && break; sleep 0.05; done
  # counts that stay below the 64 MiB max pending of a subscriber on a busy machine (a slow consumer would end the run)
  n=500000; [ "$s" = reqrep ] && n=20000; [ "$s" = stream ] && n=50000; [ "$s" = fanout ] && n=100000
  before=$(mallocs)
  curl -s -o "$db/cpu.pb.gz" "http://127.0.0.1:$HTTP/debug/pprof/profile?seconds=$SECS" &
  curl_pid=$!
  line=$(build/loadgen -url "nats://127.0.0.1:$PORT" -scenario "$s" -msgs "$n")
  after=$(mallocs)
  wait "$curl_pid"
  kill -INT "$pid"; wait "$pid" 2>/dev/null || true; pid=""
  {
    echo "# $(date -u +%FT%TZ) $(go version) $(gokt --version 2>/dev/null | head -1) scenario=$s msgs=$n cpu_profile=${SECS}s (smoke unless run on an idle machine)"
    echo "$line"
    echo "server_mallocs=$((after - before)) mallocs_per_msg=$(awk -v d=$((after - before)) -v n="$n" 'BEGIN { printf "%.3f", d / n }') (includes the monitoring requests)"
    go tool pprof -top -nodecount=15 build/nats-gokt "$db/cpu.pb.gz" 2>/dev/null | sed -n '1,22p'
  } > "results/pprof-$s.txt"
  rm -rf "$db"
  head -3 "results/pprof-$s.txt"
done
