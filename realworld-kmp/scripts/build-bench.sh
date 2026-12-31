#!/usr/bin/env bash
# Builds the programs that only the measurements need, in throwaway containers, into build/dist/. Run scripts/build.sh first for the
# jar and the GraalVM program (native-image compiles for x86-64-v3 by default).
#   scripts/build-bench.sh [gokt|cgo|tuned|original|native|ktor|graal-ktor|variants|bench|all]
#     gokt-realworld-v3      gokt-realworld for x86-64-v3
#     gokt-realworld-cgo     the same with SQLite in C (github.com/mattn/go-sqlite3) in place of SQLite translated to Go
#     gokt-tuned-v3          gokt-tuned/, the service tuned for this comparison; gokt-tuned-cgo is the same with SQLite in C
#     gokt-step1-v3, -step2-v3  start gokt-tuned-v3 with only the first and the first two of its three changes
#     realworld-original-v3  the original Go program at the commit of the port
#     realworld-native-v3    the Kotlin/Native program for x86-64-v3
#     realworld-jvm-ktor, realworld-native-ktor-v3
#                            the programs on a Ktor server, Netty (realworld-ktor.jar) and CIO (x86-64-v3)
#     realworld-graal-ktor   the Ktor jar compiled by GraalVM
#     gokt-settings-v3       starts gokt-realworld-v3 with other settings of the garbage collector, the program unchanged
#     realworld-jvm-64m, -128m, -tuned, realworld-jvm-ktor-tuned
#                            start the jars with a heap limit, or with the options in scripts/jvm-tuned.options and an AOT
#                            cache; needs Java 25 and the bench program
#     bench                  the program that measures them (bench/)
set -euo pipefail
source "$(dirname "$0")/docker.sh"
GO_IMAGE=golang:1.27.2-bookworm
ORIGINAL=https://github.com/raeperd/realworld.go
ORIGINAL_COMMIT=57a13802b1bdbc97190fe753745490fa3fa0cbc8

# go_build <cgo 0|1> <script>: runs in a copy of gokt-realworld; the modules stay in a volume
go_build() {
    mkdir -p "$ROOT/build/dist"
    docker run --rm -v realworld-kmp-go:/go "$GO_IMAGE" chmod 0777 /go
    in_container -v "$ROOT/../gokt-realworld:/gokt:ro" -v realworld-kmp-go:/go \
        -e HOME=/tmp/home -e GOCACHE=/tmp/cache -e GOFLAGS=-modcacherw -e GONOSUMDB=github.com/CaspianVahagn/gokotlin \
        -e GOTOOLCHAIN=local -e GOWORK=off -e GOAMD64=v3 -e CGO_ENABLED="$1" "$GO_IMAGE" bash -euc "$2"
}

COPY='mkdir -p /tmp/src && cd /tmp/src && cp -r /gokt/go.mod /gokt/go.sum /gokt/gen . '

build_gokt() { go_build 0 "$COPY"'
    go build -o /work/build/dist/gokt-realworld-v3 ./gen/cmd/goktrealworld'; }

# The options in which androidx.sqlite:sqlite-bundled differs from the defaults, as far as they concern the speed of these requests.
# For the first x86-64 level, because the library in sqlite-bundled is compiled for it.
CGO='
    cat /work/bench/sqlite-cgo/go.sum >> go.sum
    go mod edit -require=github.com/mattn/go-sqlite3@v1.14.32 -replace=modernc.org/sqlite=/work/bench/sqlite-cgo
    export CGO_CFLAGS="-O2 -DSQLITE_DEFAULT_MEMSTATUS=0 -DSQLITE_TEMP_STORE=3 -DSQLITE_SECURE_DELETE -DSQLITE_DIRECT_OVERFLOW_READ \
        -DSQLITE_ENABLE_STAT4 -DSQLITE_OMIT_SHARED_CACHE -DSQLITE_OMIT_PROGRESS_CALLBACK"'
build_cgo() { go_build 1 "$COPY$CGO"'
    go build -o /work/build/dist/gokt-realworld-cgo ./gen/cmd/goktrealworld'; }

build_tuned() {
    local copy='mkdir -p /tmp/src && cd /tmp/src && cp -r /work/gokt-tuned/go.mod /work/gokt-tuned/go.sum /work/gokt-tuned/gen . '
    go_build 0 "$copy"'
        go build -o /work/build/dist/gokt-tuned-v3 ./gen/cmd/goktrealworldtuned'
    go_build 1 "$copy$CGO"'
        go build -o /work/build/dist/gokt-tuned-cgo ./gen/cmd/goktrealworldtuned'
    printf '#!/bin/sh\nGOGC=100 REALWORLD_QUEUE=off exec "$(dirname "$0")/gokt-tuned-v3" "$@"\n' > "$ROOT/build/dist/gokt-step1-v3"
    printf '#!/bin/sh\nGOGC=100 exec "$(dirname "$0")/gokt-tuned-v3" "$@"\n' > "$ROOT/build/dist/gokt-step2-v3"
    chmod +x "$ROOT"/build/dist/gokt-step[12]-v3
}

build_original() { go_build 0 "git clone --quiet $ORIGINAL /tmp/original && cd /tmp/original && git checkout --quiet $ORIGINAL_COMMIT
    go build -o /work/build/dist/realworld-original-v3 ."; }

build_native() {
    NATIVE_CPU=x86-64-v3 gradle_in_container linkReleaseExecutableLinuxX64
    install -D -m 755 "$ROOT/build/bin/linuxX64/releaseExecutable/realworld-native.kexe" "$ROOT/build/dist/realworld-native-v3"
}

build_ktor() {
    gradle_in_container -Pserver=ktor fatJar
    install -D -m 644 "$ROOT/build/ktor/libs/realworld-ktor.jar" "$ROOT/build/dist/realworld-ktor.jar"
    install -D -m 755 "$ROOT/scripts/realworld-jvm-ktor" "$ROOT/build/dist/realworld-jvm-ktor"
    NATIVE_CPU=x86-64-v3 gradle_in_container -Pserver=ktor linkReleaseExecutableLinuxX64
    install -D -m 755 "$ROOT/build/ktor/bin/linuxX64/releaseExecutable/realworld-native.kexe" "$ROOT/build/dist/realworld-native-ktor-v3"
}

build_graal_ktor() {
    docker build -q -t "$GRAAL_IMAGE" -f "$ROOT/docker/graal.Dockerfile" "$ROOT/docker" >/dev/null
    # the options and the metadata are in META-INF/native-image of the jar
    in_container "$GRAAL_IMAGE" -jar build/dist/realworld-ktor.jar -o build/dist/realworld-graal-ktor
}

# variant <name> <program> <settings>: a script that starts the program with other settings
variant() { printf '#!/bin/sh\n%s exec "$(dirname "$0")/%s" "$@"\n' "$3" "$2" > "$ROOT/build/dist/$1"; chmod +x "$ROOT/build/dist/$1"; }

build_variants() {
    local options; options=$(grep -v '^#' "$ROOT/scripts/jvm-tuned.options" | tr '\n' ' ')
    variant gokt-settings-v3 gokt-realworld-v3 GOGC=400
    variant realworld-jvm-64m realworld-jvm 'JAVA_OPTS="-Xmx64m"'
    variant realworld-jvm-128m realworld-jvm 'JAVA_OPTS="-Xmx128m"'
    # the AOT cache has the classes loaded and linked and the profiles of a short run with requests; only the Java that made it can read it
    local name
    for name in realworld-jvm realworld-jvm-ktor; do
        variant "$name-training" "$name" "JAVA_OPTS=\"$options -XX:AOTCacheOutput=\$0.aot\""
        "$ROOT/build/dist/bench" check "training=$ROOT/build/dist/$name-training"
        mv "$ROOT/build/dist/$name-training.aot" "$ROOT/build/dist/$name-tuned.aot"
        variant "$name-tuned" "$name" "JAVA_OPTS=\"$options -XX:AOTCache=\$0.aot\""
    done
}

build_tool() { go_build 0 'cd /work/bench && go build -buildvcs=false -o /work/build/dist/bench .'; }

case ${1:-all} in
    gokt) build_gokt ;;
    cgo) build_cgo ;;
    tuned) build_tuned ;;
    original) build_original ;;
    native) build_native ;;
    ktor) build_ktor ;;
    graal-ktor) build_graal_ktor ;;
    variants) build_variants ;;
    bench) build_tool ;;
    all) build_tool; build_gokt; build_cgo; build_tuned; build_original; build_native; build_ktor; build_graal_ktor; build_variants ;;
    *) sed -n '2,20p' "$0"; exit 2 ;;
esac
ls -l "$ROOT/build/dist"
