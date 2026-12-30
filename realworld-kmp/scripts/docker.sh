# Sourced by the other scripts: names, limits and how a build container is started.
# Everything that a build downloads stays in images and volumes with the prefix realworld-kmp-.

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
IMAGE=realworld-kmp-build
GRAAL_IMAGE=realworld-kmp-graal
MEMORY=${MEMORY:-8g}
CPUS=${CPUS:-6}

# Runs as the calling user, so that the files in build/ are his. No swap on top of the memory limit.
in_container() {
    docker run --rm --init --user "$(id -u):$(id -g)" --memory="$MEMORY" --memory-swap="$MEMORY" --cpus="$CPUS" \
        -v "$ROOT:/work" -w /work "$@"
}

gradle_in_container() {
    docker build -q -t "$IMAGE" -f "$ROOT/docker/build.Dockerfile" "$ROOT/docker" >/dev/null
    in_container \
        -v realworld-kmp-gradle:/cache/gradle -v realworld-kmp-konan:/cache/konan \
        -e VERSION -e VCS_REVISION -e VCS_TIME -e VCS_MODIFIED -e NATIVE_CPU \
        "$IMAGE" gradle --no-daemon --console=plain "$@"
}
