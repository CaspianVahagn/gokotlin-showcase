#!/usr/bin/env bash
# Throughput and latency of nats-server and nats-gokt with tools/loadgen (nats.go), a fresh server process per run.
#   scripts/bench.sh            3 rounds alternating ABBA (ref, gokt / gokt, ref / ref, gokt), sizes 16 B, 128 B, 1 KiB, the
#                               median per cell into results/throughput.txt. Idle machine only.
#                               A failed run is a "failed" raw line; its cell has the median of the others and "failed n/3".
#   SMOKE=1 scripts/bench.sh    one round, 128 B, few messages, results/throughput-smoke.txt: checks that everything runs.
# Scenarios: pub, pubsub (1:1), fanout (1:10), queue (1 pub : 5 workers), reqrep (p50/p99/p99.9), stream (nats-gokt only:
# publish with PubAck, pull + ack; there is no nats-server counterpart, JetStream is another API).
# Needs build/nats-server (scripts/fetch-reference.sh) and build/nats-gokt (scripts/build.sh).
set -euo pipefail
cd "$(dirname "$0")/.."
PORT=${PORT:-14222}
if [ "${SMOKE:-0}" = 1 ]; then
  ROUNDS=1; SIZES=(128); MSGS=50000; REQS=2000; STREAM_MSGS=5000; OUT=results/throughput-smoke.txt
else
  ROUNDS=3; SIZES=(16 128 1024); MSGS=500000; REQS=20000; STREAM_MSGS=100000; OUT=results/throughput.txt
fi
SCENARIOS=(pub pubsub fanout queue reqrep)
go build -o build/loadgen ./tools/loadgen
mkdir -p results/raw
raw=results/raw/bench-$(date -u +%Y%m%dT%H%M%SZ).txt
: > "$raw"
pid=""
cleanup() { [ -n "$pid" ] && kill "$pid" 2>/dev/null || true; }
trap cleanup EXIT

wait_port() {
  for _ in $(seq 100); do (exec 3<>/dev/tcp/127.0.0.1/"$PORT") 2>/dev/null && return 0; sleep 0.05; done
  echo "server on $PORT did not start" >&2; return 1
}

start_server() { # kind [extra args]
  local kind=$1; shift
  if [ "$kind" = ref ]; then build/nats-server -a 127.0.0.1 -p "$PORT" "$@" > /dev/null 2>&1 &
  else build/nats-gokt -a 127.0.0.1 -p "$PORT" "$@" > /dev/null 2>&1 & fi
  pid=$!
  wait_port
}

stop_server() { kill -INT "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; pid=""; }

# One loadgen run against the running server. A failed one (a slow consumer disconnect, say) is noted and the bench goes on.
load() { # kind scenario size msgs
  local line
  line=$(build/loadgen -url "nats://127.0.0.1:$PORT" -scenario "$2" -size "$3" -msgs "$4") || line="scenario=$2 size=$3 msgs=$4 failed"
  echo "server=$1 $line" | tee -a "$raw"
}

run() { # kind scenario size msgs
  start_server "$1"
  load "$@"
  stop_server
}

for ((r = 0; r < ROUNDS; r++)); do
  order=(ref gokt); [ $((r % 2)) = 1 ] && order=(gokt ref)
  for size in "${SIZES[@]}"; do
    for s in "${SCENARIOS[@]}"; do
      n=$MSGS; [ "$s" = reqrep ] && n=$REQS
      for kind in "${order[@]}"; do run "$kind" "$s" "$size" "$n"; done
    done
    db=$(mktemp -d)/bench.db
    start_server gokt --store "$db"
    load gokt stream "$size" "$STREAM_MSGS"
    stop_server
    rm -rf "$(dirname "$db")"
  done
done

field() { sed -n "s/.* $1=\([0-9.]*\).*/\1/p"; }
median() { sort -n | awk '{ a[NR] = $1 } END { if (NR) print a[int((NR + 1) / 2)]; else print "-" }'; }
cell() { grep "server=$1 scenario=$2 size=$3 " "$raw" | field "$4" | median; } # of the runs that did not fail
failed() { # kind scenario size: " failed n/rounds" when runs failed
  local n
  n=$(grep -c "server=$1 scenario=$2 size=$3 .* failed$" "$raw") && echo " failed $n/$ROUNDS" || true
}

{
  echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) $(gokt --version 2>/dev/null | head -1) nats-server=v2.15.4 rounds=$ROUNDS (ABBA, median) msgs=$MSGS reqs=$REQS stream_msgs=$STREAM_MSGS"
  printf '%-15s %6s %14s %14s %7s\n' scenario size nats-server nats-gokt ratio
  for size in "${SIZES[@]}"; do
    for s in "${SCENARIOS[@]}"; do
      a=$(cell ref "$s" "$size" rate); b=$(cell gokt "$s" "$size" rate)
      printf '%-15s %6s %14s %14s %7s\n' "$s" "$size" "$a$(failed ref "$s" "$size")" "$b$(failed gokt "$s" "$size")" \
        "$(awk -v a="$a" -v b="$b" 'BEGIN { if (a > 0 && b > 0) printf "%.2f", b / a; else print "-" }')"
    done
    for q in p50_us p99_us p999_us; do
      printf '%-15s %6s %14s %14s\n' "reqrep $q" "$size" "$(cell ref reqrep "$size" $q)" "$(cell gokt reqrep "$size" $q)"
    done
    printf '%-15s %6s %14s %14s   (publish with PubAck; consume %s msgs/s)\n' stream "$size" - "$(cell gokt stream "$size" rate)$(failed gokt stream "$size")" "$(cell gokt stream "$size" consume_rate)"
  done
  echo "rates in msgs/s, latencies in microseconds; raw lines: $raw"
} > "$OUT"
cat "$OUT"
