#!/usr/bin/env bash
# Runs the unit tests in a container.   scripts/test.sh [jvm|native|ktor|all]
set -euo pipefail
source "$(dirname "$0")/docker.sh"
case ${1:-all} in
    jvm) gradle_in_container jvmTest ;;
    native) gradle_in_container linuxX64Test ;;
    ktor) gradle_in_container -Pserver=ktor jvmTest linuxX64Test ;;
    all) gradle_in_container jvmTest linuxX64Test; gradle_in_container -Pserver=ktor jvmTest linuxX64Test ;;
    *) sed -n '2p' "$0"; exit 2 ;;
esac
