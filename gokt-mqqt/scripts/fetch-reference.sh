#!/usr/bin/env bash
# Clones mochi-mqtt/server at tag v2.7.9 into reference/mochi-mqtt if it is missing and checks the commit (5b7f94b).
set -euo pipefail
cd "$(dirname "$0")/.."
DIR=reference/mochi-mqtt
if [ ! -d "$DIR/.git" ]; then
  mkdir -p reference
  git -c advice.detachedHead=false clone --quiet --branch v2.7.9 --depth 1 https://github.com/mochi-mqtt/server "$DIR"
fi
actual=$(git -C "$DIR" rev-parse --short=7 HEAD)
if [ "$actual" != "5b7f94b" ]; then
  echo "reference/mochi-mqtt is at $actual, expected 5b7f94b (v2.7.9)" >&2
  exit 1
fi
echo "reference/mochi-mqtt at v2.7.9 ($actual)"
