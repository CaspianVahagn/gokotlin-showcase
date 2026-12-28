#!/usr/bin/env bash
# run.sh <server program> [case...]: runs every case against a fresh server and compares with the recorded results.
# The program takes -a <host> -p <port> and --profile <name> (settings sets: limits, auth, token, keepalive). The reference
# nats-server is recognised by its --version and gets -c cases/profiles/<name>.conf instead of --profile.
# Environment: PORT (default 18270), RECORD=1 writes the results into cases/expected (record.sh), KEEP=dir keeps the outputs.
set -u
here=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 1 ] || { echo "usage: run.sh <server program> [case...]" >&2; exit 2; }
prog=$1; shift
command -v "$prog" >/dev/null 2>&1 || [ -x "$prog" ] || { echo "no such program: $prog" >&2; exit 2; }
case $prog in */*) prog=$(cd "$(dirname "$prog")" && pwd)/$(basename "$prog") ;; esac
only=" $* "
PORT=${PORT:-18270}
work=$(mktemp -d "${TMPDIR:-/var/tmp}/nats-acceptance.XXXXXX") || exit 2
pid=""
stop() {
  [ -n "$pid" ] || return 0
  kill "$pid" 2>/dev/null
  for _ in $(seq 100); do kill -0 "$pid" 2>/dev/null || break; sleep 0.05; done
  kill -9 "$pid" 2>/dev/null
  wait "$pid" 2>/dev/null
  pid=""
}
trap 'stop; rm -rf "$work"' EXIT
(cd "$here/tool" && GOWORK=off GOFLAGS=-mod=readonly go build -o "$work/tool" .) || { echo "the helper in tool/ does not build" >&2; exit 2; }
original=0
timeout 10 "$prog" --version </dev/null 2>&1 | grep -q '^nats-server: ' && original=1

start() { # profile
  local args=(-a 127.0.0.1 -p "$PORT")
  if [ -n "$1" ] && [ "$1" != default ]; then
    if [ "$original" = 1 ]; then args+=(-c "$here/cases/profiles/$1.conf"); else args+=(--profile "$1"); fi
  fi
  if (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null; then echo "port $PORT is in use" >&2; exit 2; fi
  "$prog" "${args[@]}" </dev/null >"$work/server.log" 2>&1 &
  pid=$!
  for _ in $(seq 100); do
    kill -0 "$pid" 2>/dev/null || return 1
    (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null && { sleep 0.1; return 0; }
    sleep 0.05
  done
  return 1
}

total=0; passed=0
run_case() { # name profile tool-args...
  local name=$1 profile=$2 reason out; shift 2
  [ "$only" != "  " ] && [[ "$only" != *" $name "* ]] && return 0
  total=$((total + 1))
  out="$work/$name.txt"
  if ! start "$profile"; then echo "FAIL $name: the server did not start"; stop; return; fi
  timeout 120 "$work/tool" -addr "127.0.0.1:$PORT" -data "$here/cases/data" "$@" </dev/null >"$out" 2>&1
  local alive=1; kill -0 "$pid" 2>/dev/null || alive=0
  stop
  [ -n "${KEEP:-}" ] && { mkdir -p "$KEEP"; cp "$out" "$KEEP/"; }
  if [ "$alive" = 0 ]; then echo "FAIL $name: the server ended during the case"; return; fi
  if [ "${RECORD:-}" = 1 ]; then cp "$out" "$here/cases/expected/$name.txt"; passed=$((passed + 1)); return; fi
  if cmp -s "$here/cases/expected/$name.txt" "$out"; then passed=$((passed + 1)); return; fi
  reason=$(awk -F'\t' -v n="$name" '$1 == n { print $2 }' "$here/cases/documented.tsv" 2>/dev/null)
  if [ -n "$reason" ] && cmp -s "$here/cases/expected/$name.documented.txt" "$out"; then
    echo "documented $name: $reason"; passed=$((passed + 1)); return
  fi
  echo "FAIL $name: first difference: $(diff "$here/cases/expected/$name.txt" "$out" 2>&1 | grep -m2 '^[<>]' | cut -c1-160 | tr '\n' ' ')"
}

shopt -s nullglob
for f in "$here"/cases/raw/*.txt; do
  run_case "raw-$(basename "$f" .txt)" "$(sed -n 's/^@profile \(.*\)$/\1/p' "$f")" raw "$f"
done
while read -r name profile; do
  run_case "$name" "$profile" scenario "$name"
done < "$here/cases/scenarios.txt"

echo "$passed/$total passed"
[ "$total" -gt 0 ] && [ "$passed" -eq "$total" ]
