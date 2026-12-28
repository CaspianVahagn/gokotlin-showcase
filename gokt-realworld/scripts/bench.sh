#!/usr/bin/env bash
# Throughput: tools/loadgen against each server (fresh process, in-memory database, same flags) for $DURATION seconds per run.
# Order alternates between the runs. Output: results/raw/throughput.txt. Needs build/ from scripts/build.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
DURATION=${DURATION:-8s}
CLIENTS=${CLIENTS:-16}
RUNS=${RUNS:-3}
go build -o build/loadgen ./tools/loadgen
OUT=results/raw/throughput.txt
mkdir -p results/raw
{
  echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) clients=$CLIENTS duration=$DURATION runs=$RUNS (server logs go to /dev/null)"
} > "$OUT"

run() { # name binary port scenario
  local name=$1 bin=$2 port=$3 scenario=$4
  "$bin" -port "$port" > /dev/null 2>&1 &
  local pid=$!
  for _ in $(seq 50); do curl -sf "http://localhost:$port/health" > /dev/null && break; sleep 0.1; done
  printf '%-8s ' "$name" | tee -a "$OUT"
  ./build/loadgen -url "http://localhost:$port" -duration "$DURATION" -c "$CLIENTS" -scenario "$scenario" | tee -a "$OUT"
  kill "$pid"; wait "$pid" 2>/dev/null || true
}

for scenario in articles article login; do
  for i in $(seq "$RUNS"); do
    if [ $((i % 2)) -eq 1 ]; then
      run go ./build/realworld-ref 18100 "$scenario"; run gokotlin ./build/gokt-realworld 18101 "$scenario"
    else
      run gokotlin ./build/gokt-realworld 18101 "$scenario"; run go ./build/realworld-ref 18100 "$scenario"
    fi
  done
done
