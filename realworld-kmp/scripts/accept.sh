#!/usr/bin/env bash
# Runs the acceptance test of gokt-realworld against the built programs.   scripts/accept.sh [native|jvm|graal]...
# Needs go and sqlite3, and a Java 25 for the jar. The variables of acceptance/run.sh (ONLY, JOBS, PORT_BASE, OUT) work here too.
set -uo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
failed=0
for target in "${@:-native jvm graal}"; do
    for name in $target; do
        echo "== $name"
        "$ROOT/../gokt-realworld/acceptance/run.sh" "$ROOT/build/dist/realworld-$name" || failed=1
    done
done
exit $failed
