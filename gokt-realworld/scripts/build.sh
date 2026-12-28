#!/usr/bin/env bash
# GOKT=<path> picks another gokt than the one on PATH.
# Builds both servers into build/: the reference (Go) and the gokotlin one, plain and stripped (-s -w), and prints their sizes.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build
scripts/fetch-reference.sh
${GOKT:-gokt} build
gofmt -l gen
go vet ./...
go build -o build/gokt-realworld ./gen/cmd/goktrealworld
go build -ldflags '-s -w' -o build/gokt-realworld.stripped ./gen/cmd/goktrealworld
(cd reference/realworld.go && go build -o ../../build/realworld-ref . && go build -ldflags '-s -w' -o ../../build/realworld-ref.stripped .)
ls -l build/gokt-realworld build/gokt-realworld.stripped build/realworld-ref build/realworld-ref.stripped | awk '{printf "%-34s %10d bytes (%.1f MiB)\n", $9, $5, $5/1048576}'
