#!/usr/bin/env bash
# Clones yuin/goldmark at tag v2.2.0 into reference/goldmark if it is missing and checks the commit (988c1c9).
set -euo pipefail
cd "$(dirname "$0")/.."
DIR=reference/goldmark
if [ ! -d "$DIR/.git" ]; then
  mkdir -p reference
  git clone --quiet --branch v2.2.0 --depth 1 https://github.com/yuin/goldmark "$DIR"
fi
actual=$(git -C "$DIR" rev-parse --short=7 HEAD)
if [ "$actual" != "988c1c9" ]; then
  echo "reference/goldmark is at $actual, expected 988c1c9 (v2.2.0)" >&2
  exit 1
fi
echo "reference/goldmark at v2.2.0 ($actual)"
