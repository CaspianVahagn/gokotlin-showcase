// mochi-ref is the reference broker of the parity and bench runs: mochi-mqtt/server v2 (the version pinned in go.mod)
// with gokt-mqqt's packet size, client and write queue limits and its auth setup. The limit of unacknowledged messages
// stays at mochi-mqtt's default (8192; gokt-mqqt has 64).
//
//	go run . -p 11883 [-http :18080] [-pprof :18080] [-auth] [-store data.bolt [-store-fsync]]
package main

import (
	"flag"
	"log"
	"log/slog"
	"net/http"
	_ "net/http/pprof" // -pprof: the profiles of scripts/pprof.sh, as gokt-mqqt --pprof serves them
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"

	mqtt "github.com/mochi-mqtt/server/v2"
	"github.com/mochi-mqtt/server/v2/hooks/auth"
	"github.com/mochi-mqtt/server/v2/hooks/storage"
	"github.com/mochi-mqtt/server/v2/hooks/storage/bolt"
	"github.com/mochi-mqtt/server/v2/listeners"
	"go.etcd.io/bbolt"
)

// boltHook is mochi-mqtt's bolt hook with one fix. In v2.7.9 its OnQosPublish stores an in-flight message without its
// packet id (the badger and pebble hooks store it), so after a restart every loaded message has id 0, they overwrite each
// other in the client's in-flight map and the one left is resent with the invalid id 0: a persistent session drained
// nothing. The id is part of the storage key ("IFM_<client>:<packet id>"), so it is read back from there.
type boltHook struct{ bolt.Hook }

func (h *boltHook) StoredInflightMessages() ([]storage.Message, error) {
	v, err := h.Hook.StoredInflightMessages()
	for i := range v {
		if j := strings.LastIndexByte(v[i].ID, ':'); j >= 0 {
			if id, perr := strconv.ParseUint(v[i].ID[j+1:], 10, 16); perr == nil {
				v[i].PacketID = uint16(id)
			}
		}
	}
	return v, err
}

func main() {
	port := flag.String("p", "1883", "TCP port of the MQTT listener")
	httpAddr := flag.String("http", "", "address of the HTTP stats listener (empty: none)")
	storePath := flag.String("store", "", "persist sessions and retained messages in this bolt file (mochi-mqtt has no SQLite hook; bolt is its embedded single-file store)")
	storeFsync := flag.Bool("store-fsync", false, "fsync every bolt write (bolt's default); without it the writes reach the OS but are not synced, like gokt-mqqt's SQLite (WAL, synchronous=NORMAL): both survive a crash of the process, not a power loss")
	maxExpiry := flag.Int64("max-message-expiry", 60*60*24, "MaximumMessageExpiryInterval in seconds; mochi-mqtt gives every message without an expiry this one (parity runs use 0: no default expiry)")
	pprofAddr := flag.String("pprof", "", "address of a net/http/pprof listener (empty: none)")
	withAuth := flag.Bool("auth", false, "the parity auth setup: user alice / secret, no anonymous clients (gokt-mqqt --parity-auth)")
	maxInflight := flag.Int("max-inflight", 0, "unacknowledged QoS 1/2 messages per client (0: the default of mochi-mqtt, 8192; gokt-mqqt allows 64)")
	flag.Parse()

	server := mqtt.New(&mqtt.Options{
		InlineClient:           false,
		SysTopicResendInterval: 10,
		Logger:                 slog.New(slog.NewTextHandler(os.Stderr, &slog.HandlerOptions{Level: slog.LevelError})),
	})
	// defaults of gokt-mqqt's limits { } (src/main/kotlin/mqqt/config/Config.kt)
	server.Options.Capabilities.MaximumPacketSize = 256 * 1024
	server.Options.Capabilities.MaximumClients = 100_000
	server.Options.Capabilities.MaximumClientWritesPending = 1024
	server.Options.Capabilities.MaximumMessageExpiryInterval = *maxExpiry
	if *maxInflight > 0 {
		server.Options.Capabilities.MaximumInflight = uint16(*maxInflight)
	}

	if *storePath != "" {
		opts := &bolt.Options{Path: *storePath, Options: &bbolt.Options{Timeout: 500 * time.Millisecond, NoSync: !*storeFsync}}
		if err := server.AddHook(new(boltHook), opts); err != nil {
			log.Fatal(err)
		}
	}
	if *withAuth {
		err := server.AddHook(new(auth.Hook), &auth.Options{Ledger: &auth.Ledger{
			Auth: auth.AuthRules{{Username: "alice", Password: "secret", Allow: true}},
		}})
		if err != nil {
			log.Fatal(err)
		}
	} else if err := server.AddHook(new(auth.AllowHook), nil); err != nil {
		log.Fatal(err)
	}
	if err := server.AddListener(listeners.NewTCP(listeners.Config{ID: "tcp", Address: ":" + *port})); err != nil {
		log.Fatal(err)
	}
	if *httpAddr != "" {
		if err := server.AddListener(listeners.NewHTTPStats(listeners.Config{ID: "stats", Address: *httpAddr}, server.Info)); err != nil {
			log.Fatal(err)
		}
	}

	if *pprofAddr != "" {
		go func() { log.Println(http.ListenAndServe(*pprofAddr, nil)) }()
	}

	sigs := make(chan os.Signal, 1)
	signal.Notify(sigs, syscall.SIGINT, syscall.SIGTERM)
	if err := server.Serve(); err != nil {
		log.Fatal(err)
	}
	<-sigs
	_ = server.Close()
}
