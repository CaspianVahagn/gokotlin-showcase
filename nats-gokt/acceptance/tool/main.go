// The acceptance helper: runs one case against a running NATS server and prints what the server did, in a canonical form.
//
//	natsaccept -addr host:port raw cases/raw/x.txt
//	natsaccept -addr host:port [-data cases/data] scenario <name>
//	natsaccept list
package main

import (
	"flag"
	"fmt"
	"os"
	"sort"
	"time"
)

var (
	addr    = flag.String("addr", "127.0.0.1:4222", "server address")
	dataDir = flag.String("data", "cases/data", "data directory of the scenarios")
)

type scenario struct {
	profile string
	run     func()
}

var scenarios = map[string]scenario{}

func register(name string, run func()) { scenarios[name] = scenario{"default", run} }

func registerWith(profile, name string, run func()) { scenarios[name] = scenario{profile, run} }

func main() {
	flag.Parse()
	switch flag.Arg(0) {
	case "raw":
		runRaw(flag.Arg(1))
	case "scenario":
		s, ok := scenarios[flag.Arg(1)]
		if !ok {
			fmt.Fprintln(os.Stderr, "unknown scenario", flag.Arg(1))
			os.Exit(2)
		}
		done := make(chan struct{})
		go func() {
			defer close(done)
			s.run()
		}()
		select {
		case <-done:
		case <-time.After(90 * time.Second):
			fmt.Println("scenario timed out")
			os.Exit(1)
		}
	case "list":
		var l []string
		for n, s := range scenarios {
			l = append(l, n+" "+s.profile)
		}
		sort.Strings(l)
		for _, s := range l {
			fmt.Println(s)
		}
	default:
		fmt.Fprintln(os.Stderr, "usage: natsaccept [-addr a] raw file | scenario name | list")
		os.Exit(2)
	}
}
