#!/usr/bin/env bash
# Wall time of every revision, original against port, a fresh process per run, the order alternating.
#   scripts/bench.sh measurements.txt            RUNS=3, revisions 1 to 10, idle machine only
# Needs scripts/fetch-reference.sh first. Output: results/raw/bench.txt.
set -euo pipefail
export LC_ALL=C
cd "$(dirname "$0")/.."
DATA=${1:?usage: scripts/bench.sh <measurements file>}
RUNS=${RUNS:-3}
REVISIONS=${REVISIONS:-"1 2 3 4 5 6 7 8 9 10"}
OUT=results/raw/bench.txt
mkdir -p results/raw build
(cd reference/go-1brc && go build -o ../../build/orig .)
go build -o build/port ./gen/cmd/*
echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) runs=$RUNS rows=$(wc -l < "$DATA")" | tee "$OUT"
run() { # name revision
  local line TIMEFORMAT='seconds=%R cpu=%U'
  line=$( { time "build/$1" "-revision=$2" "$DATA" > "results/raw/$1-$2.out"; } 2>&1 | tail -1)
  echo "$1 r$2 $line" | tee -a "$OUT"
}
for r in $REVISIONS; do
  for i in $(seq "$RUNS"); do
    if [ $((i % 2)) -eq 1 ]; then run orig "$r"; run port "$r"; else run port "$r"; run orig "$r"; fi
  done
  cmp "results/raw/orig-$r.out" "results/raw/port-$r.out"
done
