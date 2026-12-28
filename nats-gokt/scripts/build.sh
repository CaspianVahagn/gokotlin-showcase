#!/usr/bin/env bash
# Builds nats-gokt (Kotlin -> gen/ with gokt build, then go build) plain and stripped (-s -w), the stripped nats-server of the
# reference next to it (build/nats-server from scripts/fetch-reference.sh is the plain one), and writes the sizes to
# results/size.txt. Both servers are built with CGO_ENABLED=0 and the same Go.
set -euo pipefail
cd "$(dirname "$0")/.."
gokt build
mkdir -p build results
export CGO_ENABLED=0
go build -o build/nats-gokt ./gen/cmd/natsgokt
go build -ldflags "-s -w" -o build/nats-gokt-stripped ./gen/cmd/natsgokt
if [ -d reference/nats-server ]; then
  (cd reference/nats-server && GOWORK=off go build -o ../../build/nats-server . && GOWORK=off go build -ldflags "-s -w" -o ../../build/nats-server-stripped .)
fi
size() { [ -f "$1" ] && stat -c %s "$1" || echo -; }
{
  echo "# $(date -u +%FT%TZ) $(go version) $(gokt --version 2>/dev/null | head -1) nats-server=v2.15.4 CGO_ENABLED=0"
  printf '%-12s %12s %12s\n' binary plain stripped
  printf '%-12s %12s %12s\n' nats-server "$(size build/nats-server)" "$(size build/nats-server-stripped)"
  printf '%-12s %12s %12s\n' nats-gokt "$(size build/nats-gokt)" "$(size build/nats-gokt-stripped)"
  echo "sqlite_symbols_bytes $(go tool nm -size build/nats-gokt | awk '$4 ~ /modernc\.org/ { s += $2 } END { print s }') (modernc.org/sqlite in nats-gokt, symbol sizes only)"
  echo "bytes; nats-server includes JetStream, clustering, TLS, MQTT and websockets, nats-gokt only the subset of the README"
} > results/size.txt
cat results/size.txt
