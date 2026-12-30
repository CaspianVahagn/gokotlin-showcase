#!/usr/bin/env bash
# Builds the programs in throwaway containers and puts them into build/dist/.
#   scripts/build.sh [native|jvm|graal|all]      VERSION=v1.0.0 sets the version; MEMORY=8g CPUS=6 limit a container
set -euo pipefail
source "$(dirname "$0")/docker.sh"

export VERSION=${VERSION:-}
VCS_REVISION=$(git -C "$ROOT" rev-parse HEAD 2>/dev/null || true)
VCS_TIME=$(TZ=UTC git -C "$ROOT" log -1 --format=%cd --date=format-local:%Y-%m-%dT%H:%M:%SZ 2>/dev/null || true)
VCS_MODIFIED=$([ -z "$(git -C "$ROOT" status --porcelain . 2>/dev/null)" ] && echo false || echo true)
export VCS_REVISION VCS_TIME VCS_MODIFIED

DIST=$ROOT/build/dist

build_jvm() {
    gradle_in_container fatJar
    install -D -m 644 "$ROOT/build/libs/realworld.jar" "$DIST/realworld.jar"
    install -D -m 755 "$ROOT/scripts/realworld-jvm" "$DIST/realworld-jvm"
}

build_native() {
    gradle_in_container linkReleaseExecutableLinuxX64
    install -D -m 755 "$ROOT/build/bin/linuxX64/releaseExecutable/realworld-native.kexe" "$DIST/realworld-native"
}

build_graal() {
    [ -f "$DIST/realworld.jar" ] || build_jvm
    docker build -q -t "$GRAAL_IMAGE" -f "$ROOT/docker/graal.Dockerfile" "$ROOT/docker" >/dev/null
    # the options are in META-INF/native-image of the jar
    in_container "$GRAAL_IMAGE" -jar build/dist/realworld.jar -o build/dist/realworld-graal
}

case ${1:-all} in
    jvm) build_jvm ;;
    native) build_native ;;
    graal) build_graal ;;
    all) build_jvm; build_native; build_graal ;;
    *) sed -n '2,3p' "$0"; exit 2 ;;
esac
ls -l "$DIST"
