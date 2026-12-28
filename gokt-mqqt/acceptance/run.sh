#!/usr/bin/env bash
# run.sh <broker program> [case...]: runs every case against a fresh broker and compares with the recorded results.
# The program takes -p <port>, --sys-interval 0 and --parity-auth (user alice / secret, no anonymous clients). The reference
# broker's wrapper (flags -auth and -max-message-expiry) is recognised by its help text.
# Environment: PORT (default 18250), RECORD=1 writes the results into cases/expected (record.sh), KEEP=dir keeps the outputs.
set -u
here=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 1 ] || { echo "usage: run.sh <broker program> [case...]" >&2; exit 2; }
prog=$1; shift
command -v "$prog" >/dev/null 2>&1 || [ -x "$prog" ] || { echo "no such program: $prog" >&2; exit 2; }
case $prog in */*) prog=$(cd "$(dirname "$prog")" && pwd)/$(basename "$prog") ;; esac
only=" $* "
PORT=${PORT:-18250}
work=$(mktemp -d "${TMPDIR:-/var/tmp}/mqtt-acceptance.XXXXXX") || exit 2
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
timeout 10 "$prog" --help </dev/null 2>&1 | grep -q 'max-message-expiry' && original=1

start() { # profile
  local args=(-p "$PORT")
  if [ "$original" = 1 ]; then
    args+=(-max-message-expiry 0); [ "$1" = auth ] && args+=(-auth)
  else
    args+=(--sys-interval 0); [ "$1" = auth ] && args+=(--parity-auth)
  fi
  if (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null; then echo "port $PORT is in use" >&2; exit 2; fi
  "$prog" "${args[@]}" </dev/null >"$work/broker.log" 2>&1 &
  pid=$!
  for _ in $(seq 100); do
    kill -0 "$pid" 2>/dev/null || return 1
    (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null && return 0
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
  if ! start "$profile"; then echo "FAIL $name: the broker did not start"; stop; return; fi
  timeout 120 "$work/tool" -addr "127.0.0.1:$PORT" -data "$here/cases/data" "$@" </dev/null >"$out" 2>&1
  local alive=1; kill -0 "$pid" 2>/dev/null || alive=0
  stop
  [ -n "${KEEP:-}" ] && { mkdir -p "$KEEP"; cp "$out" "$KEEP/"; }
  if [ "$alive" = 0 ]; then echo "FAIL $name: the broker ended during the case"; return; fi
  if [ "${RECORD:-}" = 1 ]; then cp "$out" "$here/cases/expected/$name.txt"; passed=$((passed + 1)); return; fi
  if cmp -s "$here/cases/expected/$name.txt" "$out"; then passed=$((passed + 1)); return; fi
  reason=$(awk -F'\t' -v n="$name" '$1 == n { print $2 }' "$here/cases/documented.tsv" 2>/dev/null)
  if [ -n "$reason" ] && cmp -s "$here/cases/expected/$name.documented.txt" "$out"; then
    echo "documented $name: $reason"; passed=$((passed + 1)); return
  fi
  echo "FAIL $name: first difference: $(diff "$here/cases/expected/$name.txt" "$out" 2>&1 | grep -m2 '^[<>]' | cut -c1-160 | tr '\n' ' ')"
}

shopt -s nullglob
for f in "$here"/cases/raw/*.mqs; do
  run_case "raw-$(basename "$f" .mqs)" "$(awk '$1 == "profile" { print $2 }' "$f")" raw "$f"
done
while read -r name profile; do
  run_case "$name" "$profile" scenario "$name"
done < "$here/cases/scenarios.txt"

echo "$passed/$total passed"
[ "$total" -gt 0 ] && [ "$passed" -eq "$total" ]
