#!/usr/bin/env bash
# A fair line count against nats-server: both servers, built with coverage, run the same workload (every parity session, the
# loadgen scenarios, monitoring, a slow consumer, the login timeout, a drain). tools/fairloc marks the lines they used,
# tools/fairloc/area.py sums them per area without the features only one of them has (FOREIGN and tools/fairloc/area.py). The
# picks are by name and by hand, so the totals are estimates. Everything is built in build/fair; ports 15222.. and 16222...
# Needs build/ from scripts/build.sh, reference/ and python3. Output: results/loc-fair.txt.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$PWD W=$PWD/build/fair
export GOWORK=off CGO_ENABLED=0
FOREIGN=route,routes,router,routed,gateway,gateways,gw,gwy,leaf,leafs,leafnode,leafnodes,jet,jetstream,js,jsa,mqtt,websocket,ws
FOREIGN+=,ocsp,ocspr,tls,jwt,nkey,nkeys,account,accounts,acc,accs,acct,cluster,clusters,trace,tracing,msgtrace,mt,raft,sys,system
FOREIGN+=,operator,operators,compression,compress,s2,proxy,proxies,service,services,si,mapping,mappings,stream,streams,import
FOREIGN+=,imports,export,exports,callout,bcrypt,shadow,lnoc,internal,resolver,trusted,pinned
FOREIGN+=,debugf,noticef,tracef,warnf,errorf,errorc,fatalf,debug
# the JSON fields of nats-gokt's monitoring: other fields of nats-server's do not count
TAGS=$(grep -oE 'var [a-zA-Z]+:' src/main/kotlin/natsgokt/server/Monitor.kt | sed -E 's/var //; s/://; s/([A-Z])/_\L\1/g' | tr '\n' ',')qgroup,status

rm -rf "$W"
mkdir -p "$W/bin" "$W/gokt"
cp -r reference/nats-server "$W/nats"
cp -r go.mod go.sum gen src "$W/gokt/"
grep -rl '^//line' "$W/gokt/gen" | xargs sed -i 's#^//line #// line #' # positions of the Go files, not of the Kotlin ones
(cd "$W/nats" && go build -cover -coverpkg=./... -covermode=set -o ../bin/nats .)
(cd "$W/gokt" && go build -cover -coverpkg=./gen/... -covermode=set -o ../bin/gokt ./gen/cmd/natsgokt)
(cd tools/fairloc && go build -o "$W/bin/fairloc" .)
go build -o "$W/bin/parity" ./tools/parity
go build -o "$W/bin/loadgen" ./tools/loadgen

workload() ( # kind port
  kind=$1 port=$2 http=$(($2 + 1)) monitor=--http ldm=INT pid=
  [ "$kind" = nats ] && { monitor=-m; ldm=USR2; }
  export GOCOVERDIR=$W/cov-$kind
  mkdir -p "$GOCOVERDIR"
  trap '[ -z "$pid" ] || kill "$pid" 2>/dev/null || true' EXIT
  up() {
    "$W/bin/$kind" -a 127.0.0.1 -p "$port" "$@" > /dev/null 2>&1 &
    pid=$!
    for _ in $(seq 100); do (exec 3<>/dev/tcp/127.0.0.1/"$port") 2>/dev/null && return 0; sleep 0.05; done
    echo "$kind on $port did not start" >&2; return 1
  }
  down() { kill -INT "$pid"; wait "$pid" 2>/dev/null || true; pid=; }
  profile() { # name: the server arguments, in $args
    args=()
    [ -z "$1" ] && return 0
    if [ "$kind" = nats ]; then args=(-c "$ROOT/tools/sessions/profiles/$1.conf"); else args=(--profile "$1"); fi
  }
  for s in tools/sessions/*.txt; do
    profile "$(sed -n 's/^@profile \(.*\)$/\1/p' "$s")"
    up "${args[@]}"; "$W/bin/parity" -addr "127.0.0.1:$port" -out "$W/transcripts-$kind" "$s"; down
  done
  for s in pub pubsub fanout queue reqrep; do
    n=100000; [ "$s" = reqrep ] && n=3000
    up; "$W/bin/loadgen" -url "nats://127.0.0.1:$port" -scenario "$s" -size 1024 -msgs "$n"; down
  done
  up "$monitor" "$http"; python3 tools/fairloc/workload.py monitor "$port" "$http"; down
  up "$monitor" "$http"; python3 tools/fairloc/workload.py slow "$port" "$http"; down
  profile token; up "${args[@]}"; python3 tools/fairloc/workload.py idle "$port"; down
  up; (sleep 1; kill -"$ldm" "$pid") & python3 tools/fairloc/workload.py ldm "$port"; wait "$pid" 2>/dev/null || true; pid=
  go tool covdata textfmt -i="$GOCOVERDIR" -o="$W/$kind.cov"
)
workload nats 15222 > "$W/nats.log" 2>&1 & a=$!
workload gokt 16222 > "$W/gokt.log" 2>&1 & b=$!
wait "$a" || { tail "$W/nats.log" >&2; exit 1; }
wait "$b" || { tail "$W/gokt.log" >&2; exit 1; }
diff -r "$W/transcripts-nats" "$W/transcripts-gokt" # the same behaviour, or the count says nothing

"$W/bin/fairloc" -dir "$W/nats" -cov "$W/nats.cov" -mod github.com/nats-io/nats-server/v2 -foreign "$FOREIGN" -tags "$TAGS" \
  -dump "$W/nats.lines" ./... > "$W/nats-files.txt"
"$W/bin/fairloc" -dir "$W/gokt" -cov "$W/gokt.cov" -mod example.com/nats-gokt -foreign stream,streams,store \
  -dump "$W/gokt.lines" ./gen/cmd/... ./gen/natsgokt/... > "$W/gokt-files.txt"
{
  echo "# $(date -u +%FT%TZ) $(gokt --version 2>/dev/null | head -1) nats-server=v2.15.4 (non-blank, non-comment lines, shared features only, see scripts/loc-fair.sh)"
  python3 tools/fairloc/area.py "$W"
} | tee results/loc-fair.txt
