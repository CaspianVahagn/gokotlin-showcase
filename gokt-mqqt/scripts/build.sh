#!/usr/bin/env bash
# GOKT=<path> picks another gokt. Builds the reference broker (tools/mochi-ref on the mochi-mqtt module) and gokt-mqqt into
# build/, plain and stripped (-s -w), the session runner and the load generator, and writes the sizes to results/size.txt.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build results
${GOKT:-gokt} build
test -z "$(gofmt -l gen)"
go vet ./...
export CGO_ENABLED=0
(cd tools/mochi-ref && GOWORK=off go build -o ../../build/mochi-ref . && GOWORK=off go build -ldflags '-s -w' -o ../../build/mochi-ref.stripped .)
go build -o build/gokt-mqqt ./gen/cmd/goktmqqt
go build -ldflags '-s -w' -o build/gokt-mqqt.stripped ./gen/cmd/goktmqqt
go build -o build/sessionrun ./tools/sessionrun
[ -f tools/loadgen/main.go ] && go build -o build/loadgen ./tools/loadgen
{
  echo "# $(date -u +%FT%TZ) $(go version) cpus=$(nproc) gokt=$(${GOKT:-gokt} --version | head -1) CGO_ENABLED=0"
  ls -l build/mochi-ref build/mochi-ref.stripped build/gokt-mqqt build/gokt-mqqt.stripped |
    awk '{printf "%-28s %10d bytes (%.1f MiB)\n", $9, $5, $5/1048576}'
} | tee results/size.txt
