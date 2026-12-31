#!/usr/bin/env bash
# The complete measurement of start and load, for a machine that does nothing else. Build first: scripts/build.sh, scripts/build-bench.sh.
#   scripts/bench-all.sh <output directory>
# Writes results.jsonl (one JSON object per run) and tables.md (bench tables results.jsonl). Needs taskset, and Java 25 for the jar.
#   ROUNDS=2 WARM=3s WARM_JVM=14s DURATION=5s STARTS=11   runs per program, warm-up, measured time, start-ups per program
#   SERVER=0-3,8-11 CORE=0 CLIENTS=4-7,12-15              threads of the server, the one core, threads of the clients
#   DB_DIR=/dev/shm                                       where the database files are, best a tmpfs
#   ONLY='^(gokt|jvm)$'                                    only the programs with these names
#   LIMIT=170                                             minutes; no scenario starts later, and a note says what was left out
# Each scenario runs all programs in turns, a new process every time.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
[ $# = 1 ] || { sed -n '2,11p' "$0"; exit 2; }
OUT=$(mkdir -p "$1" && cd "$1" && pwd)
RESULTS=$OUT/results.jsonl
ROUNDS=${ROUNDS:-2} WARM=${WARM:-3s} WARM_JVM=${WARM_JVM:-14s} DURATION=${DURATION:-5s} STARTS=${STARTS:-11}
SERVER=${SERVER:-0-3,8-11} CORE=${CORE:-0} CLIENTS=${CLIENTS:-4-7,12-15} DB_DIR=${DB_DIR:-/dev/shm} LIMIT=${LIMIT:-170}
DIST=$ROOT/build/dist
FIVE=(gokt="$DIST/gokt-realworld-v3" gokt-cgo="$DIST/gokt-realworld-cgo" native="$DIST/realworld-native-v3" jvm="$DIST/realworld-jvm" graal="$DIST/realworld-graal")
KTOR=(native-ktor="$DIST/realworld-native-ktor-v3" jvm-ktor="$DIST/realworld-jvm-ktor" graal-ktor="$DIST/realworld-graal-ktor")
SETTINGS=(gokt-settings="$DIST/gokt-settings-v3" jvm-64m="$DIST/realworld-jvm-64m" jvm-128m="$DIST/realworld-jvm-128m" jvm-tuned="$DIST/realworld-jvm-tuned" jvm-ktor-tuned="$DIST/realworld-jvm-ktor-tuned") # the same programs, other options at the start
TUNED=(gokt-step1="$DIST/gokt-step1-v3" gokt-step2="$DIST/gokt-step2-v3" gokt-tuned="$DIST/gokt-tuned-v3" gokt-tuned-cgo="$DIST/gokt-tuned-cgo") # differ from gokt only with a database
ORIGINAL=original="$DIST/realworld-original-v3" # knows nothing of REALWORLD_CONNECTIONS, so only with the database in memory
if [ -n "${ONLY:-}" ]; then
    only() { local p; for p in "$@"; do [[ ! ${p%%=*} =~ $ONLY ]] || printf '%s\n' "$p"; done; }
    mapfile -t FIVE < <(only "${FIVE[@]}"); mapfile -t KTOR < <(only "${KTOR[@]}"); mapfile -t TUNED < <(only "${TUNED[@]}"); mapfile -t SETTINGS < <(only "${SETTINGS[@]}")
fi
ALL=("${FIVE[@]}" "${KTOR[@]}" "${SETTINGS[@]}" "${TUNED[@]}")
for p in "${ALL[@]}" "$ORIGINAL" "bench=$DIST/bench"; do [ -x "${p#*=}" ] || { echo "missing: ${p#*=}" >&2; exit 1; }; done
[ ! -e "$RESULTS" ] || { echo "$RESULTS exists already" >&2; exit 1; }

say() { echo "$(date +%T) $*" >&2; }
note() { say "$*"; printf '{"note":"%s"}\n' "$*" >> "$RESULTS"; }
bench() { taskset -c "$CLIENTS" "$DIST/bench" "$@"; }

busy() { # percent of one core that the machine uses, over two seconds
    local u n s i w q sq a
    read -r _ u n s i w q sq _ < /proc/stat; a=$((u + n + s + q + sq)); sleep 2
    read -r _ u n s i w q sq _ < /proc/stat; echo $(((u + n + s + q + sq - a) / 2))
}
quiet() { # waits up to a minute for a quiet machine
    local b
    for _ in $(seq "${QUIET_TRIES:-30}"); do b=$(busy); [ "$b" -ge 60 ] || return 0; done
    note "not quiet before $1: other programs use $b % of one core"
}

without() { # <pattern>: leaves out programs of load
    local p kept=()
    for p in "${programs[@]}"; do [[ $p =~ $1 ]] || kept+=("$p"); done
    programs=("${kept[@]}")
}

# load <connections> <threads of the server> <rate> <scenario>...
load() {
    local connections=$1 cpus=$2 rate=$3 programs scenario
    shift 3
    for scenario in "$@"; do
        programs=("${FIVE[@]}" "${KTOR[@]}")
        case $scenario in refused | invalid | health) ;; *) programs+=("${TUNED[@]}") ;; esac
        # the steps of the tuning: with a database file and all threads; other settings: with all threads; the heap limits: where they are tightest
        if [ "$connections" = 0 ] || [ "$cpus" = "$CORE" ]; then without '^gokt-step'; fi
        case $scenario in refused | invalid | health) ;; *) [ "$cpus" = "$CORE" ] || programs+=("${SETTINGS[@]}") ;; esac
        [ "$connections" = 8 ] || [ "$rate" != 0 ] || without '^jvm-[0-9]+m='
        [ "$connections" != 0 ] || programs+=("$ORIGINAL")
        if [ $((SECONDS / 60)) -ge "$LIMIT" ]; then note "left out after $LIMIT minutes: $scenario, connections $connections, cores $cpus"; continue; fi
        quiet "$scenario"
        bench load -scenario "$scenario" -connections "$connections" -dir "$DB_DIR" -cpus "$cpus" -rate "$rate" -rounds "$ROUNDS" \
            -warm "$WARM" -warm-of "$(printf "%s=$WARM_JVM," jvm jvm-64m jvm-128m jvm-tuned jvm-ktor jvm-ktor-tuned)" -duration "$DURATION" "${programs[@]}" >> "$RESULTS"
        say "$scenario, connections $connections, cores $cpus, rate $rate"
    done
}

say "the programs give the same answers?"
bench check "${ALL[@]}" "$ORIGINAL"
for n in 1 8; do bench check -connections $n -dir "$DB_DIR" "${ALL[@]}"; done

quiet start
bench start -n "$STARTS" -cpus "$SERVER" "${FIVE[@]}" "${KTOR[@]}" "${SETTINGS[@]}" "$ORIGINAL" >> "$RESULTS"
load 0 "$SERVER" 0 articles article login write # connections 0: in memory, the default of the programs
load 1 "$SERVER" 0 articles article login       # a file, to compare with the next line
load 8 "$SERVER" 0 articles article login edit # edit: every request takes the write lock
load 0 "$SERVER" 0 refused invalid health       # no database: HTTP, JSON and tokens
load 0 "$CORE" 0 articles article login refused invalid health
load 8 "$CORE" 0 articles article login
load 0 "$SERVER" 500 article
"$DIST/bench" tables "$RESULTS" > "$OUT/tables.md"
say "done in $((SECONDS / 60)) minutes: $OUT/tables.md"
