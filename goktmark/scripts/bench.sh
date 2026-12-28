#!/usr/bin/env bash
# Throughput: the -bench N mode of both CLIs (build/goldmark-ref = upstream goldmark, build/goktmark = the port) on the same inputs,
# a fresh process per measurement, the order alternating between the runs. Inputs:
#   data  reference/goldmark/_benchmark/cmark/_data.md, CommonMark only (no flags), $N_DATA conversions
#   gfm   reference/goldmark/README.md with -gfm (tables, autolinks, task lists), $N_GFM conversions
# Output: results/raw/throughput.txt (one bench line per CLI, input and run). Needs build/ from scripts/build.sh.
# Run it on an idle machine only; a smoke run is N_DATA=2 N_GFM=2 RUNS=1 scripts/bench.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
RUNS=${RUNS:-3}
N_DATA=${N_DATA:-300}
N_GFM=${N_GFM:-500}
OUT=${OUT:-results/raw/throughput.txt}
for b in build/goldmark-ref build/goktmark; do [ -x "$b" ] || { echo "$b missing: run scripts/build.sh" >&2; exit 1; }; done
mkdir -p "$(dirname "$OUT")"
{
  echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) runs=$RUNS n_data=$N_DATA n_gfm=$N_GFM"
} > "$OUT"

run() { # name binary input n flags...
  local name=$1 bin=$2 input=$3 n=$4
  shift 4
  printf '%-8s %-5s ' "$name" "$input" | tee -a "$OUT"
  case $input in
    data) "$bin" "$@" -bench "$n" reference/goldmark/_benchmark/cmark/_data.md ;;
    gfm) "$bin" "$@" -gfm -bench "$n" reference/goldmark/README.md ;;
  esac | tee -a "$OUT"
}

for input in data gfm; do
  n=$N_DATA
  [ "$input" = gfm ] && n=$N_GFM
  for i in $(seq "$RUNS"); do
    if [ $((i % 2)) -eq 1 ]; then
      run go ./build/goldmark-ref "$input" "$n"; run gokotlin ./build/goktmark "$input" "$n"
    else
      run gokotlin ./build/goktmark "$input" "$n"; run go ./build/goldmark-ref "$input" "$n"
    fi
  done
done
