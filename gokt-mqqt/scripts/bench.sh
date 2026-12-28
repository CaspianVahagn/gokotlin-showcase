#!/usr/bin/env bash
# Throughput / latency: tools/loadgen against each broker, a fresh broker process per run, alternating the order (ABBA:
# run 1 mochi first, run 2 gokt-mqqt first, ...). Every run line and the medians go to results/throughput.txt; the peak RSS
# of the broker (VmHWM) is part of each line. Needs build/ from scripts/build.sh.
#   DURATION=8s RUNS=3 scripts/bench.sh                     the full run (idle machine only)
#   SMOKE=1 scripts/bench.sh                                 one 2 s round of two scenarios, to check that the scripts work
#   SCENARIOS="pubsub-q1 fanout-q0" scripts/bench.sh         pick scenarios
#   GOKT_BIN=/tmp/old/gokt-mqqt OUT=/tmp/old.txt SMOKE=1 scripts/bench.sh   another gokt-mqqt binary (before / after a change)
set -euo pipefail
cd "$(dirname "$0")/.."
PORT=${PORT:-11883}
if [ -n "${SMOKE:-}" ]; then DURATION=${DURATION:-2s}; RUNS=${RUNS:-1}; SCENARIOS=${SCENARIOS:-"pubsub-q0 pubsub-q1"}; fi
DURATION=${DURATION:-8s}
RUNS=${RUNS:-3}
OUT=${OUT:-results/throughput.txt}
GOKT_BIN=${GOKT_BIN:-build/gokt-mqqt}
RAW=results/raw/bench
mkdir -p "$RAW"
for b in build/mochi-ref "$GOKT_BIN" build/loadgen; do [ -x "$b" ] || { echo "$b missing: run scripts/build.sh" >&2; exit 1; }; done

source scripts/scenarios.sh # ARGS (scenario -> loadgen arguments) and ALL
SCENARIOS=${SCENARIOS:-$ALL}

start() { # broker [extra args]
  local b=$1; shift
  case "$b" in
    mochi) build/mochi-ref -p "$PORT" "$@" > "$RAW/mochi.log" 2>&1 & ;;
    gokt)  "$GOKT_BIN" -p "$PORT" --sys-interval 0 "$@" > "$RAW/gokt.log" 2>&1 & ;;
  esac
  pid=$!
  for _ in $(seq 100); do (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null && return 0; sleep 0.05; done
  echo "broker $b did not start" >&2; exit 1
}
rss() { awk '/VmHWM/ { print $2 }' "/proc/$pid/status" 2>/dev/null || echo 0; }
stop() { [ -n "${pid:-}" ] || return 0; kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; } # no pid in the parent: `one` runs in a subshell
trap 'stop 2>/dev/null || true' EXIT

one() { # broker scenario run -> one result line
  local b=$1 s=$2 line
  if [ "$s" = persistent ]; then
    local db="$RAW/persist-$b.db"; rm -rf "$db" "$db"-*
    local store=(--store "$db"); [ "$b" = mochi ] && store=(-store "$db")
    start "$b" "${store[@]}"
    local pubLine; pubLine=$(build/loadgen -addr "127.0.0.1:$PORT" -scenario persistent -phase publish -count 1000)
    stop
    start "$b" "${store[@]}"
    line="$pubLine | $(build/loadgen -addr "127.0.0.1:$PORT" -scenario persistent -phase drain -count 1000)"
  else
    local extra=(); [[ "$b $s" = mochi*-window-64 ]] && extra=(-max-inflight 64)
    start "$b" "${extra[@]}"
    # shellcheck disable=SC2086
    line=$(build/loadgen -addr "127.0.0.1:$PORT" -duration "$DURATION" ${ARGS[$s]})
  fi
  printf '%-6s run=%d case=%s %s rss_kb=%s\n' "$b" "$3" "$s" "$line" "$(rss)"
  stop
}

{
  echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) gokt=$(gokt --version | head -1) duration=$DURATION runs=$RUNS (loadgen on paho.mqtt.golang, broker logs in $RAW)"
} > "$OUT"
for s in $SCENARIOS; do
  for i in $(seq "$RUNS"); do
    if [ $((i % 2)) -eq 1 ]; then order="mochi gokt"; else order="gokt mochi"; fi
    for b in $order; do one "$b" "$s" "$i" | tee -a "$OUT"; done
  done
done

# medians per scenario: msgs/s (connect/s for idle), p50, p99, peak RSS
{
  echo
  echo "| scenario | mochi msgs/s | gokt-mqqt msgs/s | ratio | mochi p50 / p99 | gokt-mqqt p50 / p99 | mochi RSS MiB | gokt-mqqt RSS MiB |"
  echo "|---|---|---|---|---|---|---|---|"
  awk '
    function field(line, key,   i, n, a) { n = split(line, a, " "); for (i = 1; i <= n; i++) if (index(a[i], key "=") == 1) return substr(a[i], length(key) + 2); return "" }
    function median(list,   n, a, i, j, t) { n = split(list, a, ","); for (i = 1; i <= n; i++) for (j = i + 1; j <= n; j++) if (a[j] + 0 < a[i] + 0) { t = a[i]; a[i] = a[j]; a[j] = t }; return a[int((n + 1) / 2)] }
    /^(mochi|gokt) / {
      b = $1; s = field($0, "case")
      r = field($0, "msgs/s"); if (r == "") r = field($0, "connect/s")
      key = s; if (!(key in seen)) { seen[key] = 1; order[++n] = key }
      rate[b, key] = rate[b, key] (rate[b, key] == "" ? "" : ",") r
      p50[b, key] = field($0, "p50"); p99[b, key] = field($0, "p99")
      mem[b, key] = mem[b, key] (mem[b, key] == "" ? "" : ",") field($0, "rss_kb")
    }
    END {
      for (k = 1; k <= n; k++) {
        key = order[k]; m = median(rate["mochi", key]); g = median(rate["gokt", key])
        printf "| %s | %s | %s | %.2f | %s / %s | %s / %s | %.1f | %.1f |\n", key, m, g, (m > 0 ? g / m : 0), p50["mochi", key], p99["mochi", key], p50["gokt", key], p99["gokt", key], median(mem["mochi", key]) / 1024, median(mem["gokt", key]) / 1024
      }
    }' "$OUT"
} | tee -a "$OUT"
