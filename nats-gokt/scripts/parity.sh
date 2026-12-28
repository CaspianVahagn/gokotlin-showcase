#!/usr/bin/env bash
# Runs every scripted session of tools/sessions/ (or the ones named as arguments) against nats-server and nats-gokt, each on a
# fresh server process, and byte-compares the normalised transcripts (tools/parity). A session that names `@profile <p>` runs
# nats-server with tools/sessions/profiles/<p>.conf and nats-gokt with `--profile <p>` (the same settings as DSL code,
# src/main/kotlin/natsgokt/Profiles.kt). Output: results/parity-ref/, results/parity-gokt/, the summary results/parity.txt.
# REF_ONLY=1 runs nats-server only (no diff). Needs build/ from scripts/build.sh (or scripts/fetch-reference.sh for REF_ONLY).
set -euo pipefail
cd "$(dirname "$0")/.."
PORT=${PORT:-14222}
go build -o build/parity ./tools/parity
sessions=("$@")
[ ${#sessions[@]} -eq 0 ] && sessions=(tools/sessions/*.txt)
rm -rf results/parity-ref results/parity-gokt
mkdir -p results/parity-ref results/parity-gokt

wait_port() {
  for _ in $(seq 100); do (exec 3<>/dev/tcp/127.0.0.1/"$PORT") 2>/dev/null && return 0; sleep 0.05; done
  echo "server on $PORT did not start" >&2; return 1
}

run() { # kind session
  local kind=$1 session=$2 profile pid
  profile=$(sed -n 's/^@profile \(.*\)$/\1/p' "$session")
  if [ "$kind" = ref ]; then
    local conf=()
    [ -n "$profile" ] && conf=(-c "tools/sessions/profiles/$profile.conf")
    build/nats-server -a 127.0.0.1 -p "$PORT" "${conf[@]}" > /dev/null 2>&1 &
  else
    local prof=()
    [ -n "$profile" ] && prof=(--profile "$profile")
    build/nats-gokt -a 127.0.0.1 -p "$PORT" "${prof[@]}" > /dev/null 2>&1 &
  fi
  pid=$!
  wait_port
  build/parity -addr "127.0.0.1:$PORT" -out "results/parity-$kind" "$session"
  kill "$pid"; wait "$pid" 2>/dev/null || true
}

for s in "${sessions[@]}"; do
  run ref "$s"
  [ "${REF_ONLY:-0}" = 1 ] || run gokt "$s"
done

if [ "${REF_ONLY:-0}" = 1 ]; then
  echo "parity (nats-server only): ${#sessions[@]} sessions in results/parity-ref/"
  exit 0
fi
same=0; differ=()
for s in "${sessions[@]}"; do
  name=$(basename "$s" .txt)
  if cmp -s "results/parity-ref/$name.txt" "results/parity-gokt/$name.txt"; then
    same=$((same + 1))
  else
    differ+=("$name")
  fi
done
lines=$(cat results/parity-ref/*.txt | wc -l)
{
  echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) gokt=$(gokt --version 2>/dev/null | head -1) nats-server=v2.15.4"
  echo "parity: ${#sessions[@]} sessions ($lines transcript lines), identical $same, different ${#differ[@]}"
  echo "total ${#sessions[@]}/${#differ[@]}"
  for d in "${differ[@]}"; do echo "differs: $d (diff results/parity-ref/$d.txt results/parity-gokt/$d.txt)"; done
} | tee results/parity.txt
[ ${#differ[@]} -eq 0 ]
