#!/usr/bin/env bash
# Parity: every tools/sessions/*.mqs session runs against a fresh build/mochi-ref and a fresh build/gokt-mqqt; the transcripts
# of what each broker sent are compared byte for byte. Output: results/parity.txt (one line per session, then the count
# "same/documented/different"); the transcripts land in results/raw/parity/. A session listed in
# tools/sessions/known-differences.tsv whose transcripts differ counts as "documented" (the README explains it with the spec
# clause). Exit status 1 if a transcript differs that is not documented, or an expect of gokt-mqqt fails.
# BROKERS="ref" runs the reference only, SESSIONS="a b" picks sessions by name.
# Needs build/ from scripts/build.sh. Ports: PORT (11883) for the brokers, one at a time.
set -euo pipefail
cd "$(dirname "$0")/.."
PORT=${PORT:-11883}
BROKERS=${BROKERS:-"ref gokt"}
RAW=results/raw/parity
OUT=results/parity.txt
mkdir -p "$RAW"
need=(build/sessionrun)
[[ " $BROKERS " == *" ref "* ]] && need+=(build/mochi-ref)
[[ " $BROKERS " == *" gokt "* ]] && need+=(build/gokt-mqqt)
for b in "${need[@]}"; do [ -x "$b" ] || { echo "$b missing: run scripts/build.sh" >&2; exit 1; }; done

start() { # broker profile
  local args=()
  case "$1" in
    # -max-message-expiry 0: mochi-mqtt would add a 1-day Message Expiry to every 5.0 message (docs/differences.md)
    ref)  [ "$2" = auth ] && args+=(-auth); build/mochi-ref -p "$PORT" -max-message-expiry 0 "${args[@]}" > "$RAW/$1.log" 2>&1 & ;;
    gokt) [ "$2" = auth ] && args+=(--parity-auth); build/gokt-mqqt -p "$PORT" --sys-interval 0 "${args[@]}" > "$RAW/$1.log" 2>&1 & ;;
  esac
  pid=$!
  for _ in $(seq 100); do (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null && return 0; sleep 0.05; done
  echo "broker $1 did not start" >&2; return 1
}
pid=""
stop() { [ -n "$pid" ] || return 0; kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; }
trap stop EXIT

same=0; documented=0; different=0; failed=()
known() { awk -F'\t' -v n="$1" '$1 == n { found = 1 } END { exit !found }' tools/sessions/known-differences.tsv; }
{
  echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) gokt=$(gokt --version | head -1) brokers=\"$BROKERS\""
} > "$OUT"
for f in tools/sessions/*.mqs; do
  name=$(basename "$f" .mqs)
  if [ -n "${SESSIONS:-}" ] && [[ " $SESSIONS " != *" $name "* ]]; then continue; fi
  profile=$(awk '$1 == "profile" { print $2 }' "$f")
  status=""
  for b in $BROKERS; do
    start "$b" "$profile"
    # a connection the broker answers before the session starts would skew nothing: sessionrun opens its own
    if ! build/sessionrun -addr "127.0.0.1:$PORT" "$f" > "$RAW/$name.$b.txt" 2>&1; then
      # the expectations follow the spec; the reference may miss one where its transcript is a documented difference
      if [ "$b" = gokt ] || ! known "$name"; then status="$status expect-failed($b)"; fi
    fi
    stop
  done
  differs=0
  if [ "$BROKERS" = "ref gokt" ] && ! cmp -s <(grep -v ' FAIL ' "$RAW/$name.ref.txt") <(grep -v ' FAIL ' "$RAW/$name.gokt.txt"); then differs=1; fi
  if [ -z "$status" ] && [ "$differs" -eq 0 ]; then same=$((same + 1)); printf '%-36s same\n' "$name" >> "$OUT"
  elif [ -z "$status" ] && known "$name"; then
    documented=$((documented + 1)); printf '%-36s documented %s\n' "$name" "$(awk -F'\t' -v n="$name" '$1 == n { print $2 }' tools/sessions/known-differences.tsv)" >> "$OUT"
  else
    [ "$differs" -eq 1 ] && status="$status differs"
    different=$((different + 1)); failed+=("$name"); printf '%-36s%s\n' "$name" "$status" >> "$OUT"
  fi
done
echo "parity: $same/$documented/$different (same/documented/different)" | tee -a "$OUT"
for n in "${failed[@]}"; do
  echo "--- $n"; diff "$RAW/$n.ref.txt" "$RAW/$n.gokt.txt" 2>/dev/null || cat "$RAW/$n."*.txt
done
[ "$different" -eq 0 ]
