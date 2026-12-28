#!/usr/bin/env bash
# Clones benhoyt/go-1brc into the ignored reference/go-1brc if it is missing and checks out the commit of the port.
set -euo pipefail
cd "$(dirname "$0")/.."
DIR=reference/go-1brc
if [ ! -d "$DIR/.git" ]; then
  mkdir -p reference
  git clone --quiet https://github.com/benhoyt/go-1brc "$DIR"
  git -C "$DIR" checkout --quiet bb0641a5086474d0640996e8a2aefe9721e6d814
fi
actual=$(git -C "$DIR" rev-parse HEAD)
if [ "$actual" != "bb0641a5086474d0640996e8a2aefe9721e6d814" ]; then
  echo "$DIR is at $actual, expected bb0641a5086474d0640996e8a2aefe9721e6d814" >&2
  exit 1
fi
echo "$DIR at bb0641a"
