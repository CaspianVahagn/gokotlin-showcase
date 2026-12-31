#!/usr/bin/env bash
# Build times, with CPU and memory of the build, for the programs in containers with the same limits.
#   GOKT_DIR=<gokt-realworld> scripts/bench-build.sh <output directory>     RUNS=3 MEMORY=8g CPUS=8 TARGETS='gokt jvm'
# Every run starts from the sources only, in a new container: nothing built, no daemon, an empty Go build cache. Downloads are there.
set -euo pipefail
CPUS=${CPUS:-8}
source "$(dirname "$0")/docker.sh"
OUT=$(mkdir -p "$1" && cd "$1" && pwd)
GOKT_DIR=$(cd "${GOKT_DIR:-$ROOT/../gokt-realworld}" && pwd)
RUNS=${RUNS:-3}
TARGETS=(${TARGETS:-gokt native jvm graal native-ktor jvm-ktor graal-ktor})
for run in $(seq "$RUNS"); do
    for i in "${!TARGETS[@]}"; do
        target=${TARGETS[$(((i + run - 1) % ${#TARGETS[@]}))]}
        echo "== $target, run $run"
        docker run --rm --init --user "$(id -u):$(id -g)" --memory="$MEMORY" --memory-swap="$MEMORY" --cpus="$CPUS" --network=none \
            -v "$ROOT:/kmp:ro" -v "$GOKT_DIR:/gokt:ro" -v "$OUT:/out" \
            -v realworld-kmp-gradle:/cache/gradle -v realworld-kmp-konan:/cache/konan \
            realworld-kmp-bench bash /kmp/scripts/bench-build-inside.sh "$target" "$run"
    done
done
