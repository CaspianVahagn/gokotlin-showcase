#!/usr/bin/env bash
# Runs inside the container of bench-build.sh: one program, one run. Steps: a cold build; two builds after a change in one file with
# the daemon still warm (the second counts); a build after a change without a daemon; a build without a change.
set -uo pipefail
target=$1 run=$2
G=/sys/fs/cgroup
export GOCACHE=/tmp/work/gocache
mkdir -p /tmp/work
if [ "$target" = gokt ]; then from=/gokt; else from=/kmp; fi
tar -C $from --exclude=./build --exclude=./.gradle --exclude=./gen --exclude=./.kotlin -cf - . | tar -C /tmp/work -xf - --no-same-owner
cd /tmp/work || exit 1

ktor='' libs=build/libs/realworld.jar bin=build/bin
sources=(src/*ain)
case $target in *-ktor) ktor=-Pserver=ktor libs=build/ktor/libs/realworld-ktor.jar bin=build/ktor/bin sources=(src/ktor) ;; esac
file=$(grep -rl 'missing authorization header' "${sources[@]}" | head -1)
[ -n "$file" ] || { echo "no file to change" >&2; exit 1; }
n=0
change() { n=$((n + 1)); sed -i "s/missing authorization header[0-9]*/missing authorization header$n/" "$file"; }

DAEMON=--daemon
build() {
    case $target in
        gokt) gokt --plain build && go build -o build/program ./gen/cmd/goktrealworld ;;
        native*) gradle -q --offline $DAEMON $ktor linkReleaseExecutableLinuxX64 && mkdir -p build && cp $bin/linuxX64/releaseExecutable/realworld-native.kexe build/program ;;
        jvm*) gradle -q --offline $DAEMON $ktor fatJar && cp $libs build/program ;;
        graal*) gradle -q --offline $DAEMON $ktor fatJar && "$GRAAL/bin/native-image" -jar $libs -o build/program ;;
    esac
}

usage() { awk '$1 == "usage_usec" { print $2 }' $G/cpu.stat; }
measure() { # step
    local csv=/out/$target.$run.$1.csv start cpu stop code
    start=$(date +%s%N) cpu=$(usage)
    # memory that belongs to programs, without the page cache; five times a second
    (
        while :; do
            echo "$((($(date +%s%N) - start) / 1000000)),$((($(usage) - cpu) / 1000)),$(awk '$1 == "anon" { print int($2 / 1048576) }' $G/memory.stat)"
            sleep 0.2
        done
    ) > "$csv" &
    local sampler=$!
    build > /out/$target.$run.$1.log 2>&1
    code=$?
    stop=$(date +%s%N) cpu=$(($(usage) - cpu))
    kill $sampler; wait $sampler 2>/dev/null
    awk -F, -v t="$target" -v r="$run" -v s="$1" -v w="$(((stop - start) / 1000000))" -v c="$((cpu / 1000))" -v e="$code" -v b="$(stat -c %s build/program 2>/dev/null || echo 0)" \
        '$3 > m { m = $3 } END { printf "{\"program\":\"%s\",\"run\":%d,\"step\":\"%s\",\"exit\":%d,\"wall_ms\":%d,\"cpu_ms\":%d,\"peak_mb\":%d,\"bytes\":%d}\n", t, r, s, e, w, c, m, b }' "$csv" |
        tee -a /out/builds.jsonl
}

measure cold
change; build > /dev/null 2>&1
change; measure change-warm
measure nothing-warm
gradle --stop > /dev/null 2>&1; gokt serve --stop > /dev/null 2>&1
export GOKT_SERVE=off; DAEMON=--no-daemon
change; measure change-no-daemon
