#!/usr/bin/env bash
# Clones raeperd/realworld.go into the ignored reference/realworld.go if it is missing and checks out the commit of the port.
set -euo pipefail
cd "$(dirname "$0")/.."
DIR=reference/realworld.go
if [ ! -d "$DIR/.git" ]; then
  mkdir -p reference
  git clone --quiet https://github.com/raeperd/realworld.go "$DIR"
  git -C "$DIR" checkout --quiet 57a13802b1bdbc97190fe753745490fa3fa0cbc8
fi
actual=$(git -C "$DIR" rev-parse HEAD)
if [ "$actual" != "57a13802b1bdbc97190fe753745490fa3fa0cbc8" ]; then
  echo "$DIR is at $actual, expected 57a13802b1bdbc97190fe753745490fa3fa0cbc8" >&2
  exit 1
fi
echo "$DIR at 57a1380"
