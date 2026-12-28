#!/usr/bin/env bash
# GOKT=<path> picks another gokt (the global `gokt` must be the launcher of the project's gokotlin version, see README "Building").
# Builds the reference CLI (Go, upstream goldmark) and the gokotlin CLI into build/, plain and stripped (-s -w), and prints their sizes.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build
scripts/fetch-reference.sh
${GOKT:-gokt} build
test -z "$(gofmt -l gen)"
go vet ./...
(cd tools/goldmark-ref && go build -o ../../build/goldmark-ref . && go build -ldflags '-s -w' -o ../../build/goldmark-ref.stripped .)
go build -o build/goktmark ./gen/cmd/goktmark
go build -ldflags '-s -w' -o build/goktmark.stripped ./gen/cmd/goktmark
ls -l build/goldmark-ref build/goldmark-ref.stripped build/goktmark build/goktmark.stripped |
  awk '{printf "%-34s %10d bytes (%.1f MiB)\n", $9, $5, $5/1048576}'
