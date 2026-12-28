// The acceptance helper: runs one case against a running MQTT broker and prints what the broker did, in a canonical form.
//
//	mqttaccept -addr host:port raw cases/raw/x.mqs
//	mqttaccept -addr host:port [-data cases/data] scenario <name>
//	mqttaccept list
package main

import (
	"flag"
	"fmt"
	"os"
	"sort"
)

var (
	addr    = flag.String("addr", "127.0.0.1:1883", "broker address")
	dataDir = flag.String("data", "cases/data", "data directory of the scenarios")
)

func main() {
	flag.Parse()
	switch flag.Arg(0) {
	case "raw":
		if !runRaw(flag.Arg(1)) {
			os.Exit(1)
		}
	case "scenario":
		s, ok := scenarios[flag.Arg(1)]
		if !ok {
			fmt.Fprintln(os.Stderr, "unknown scenario", flag.Arg(1))
			os.Exit(2)
		}
		runScenario(s)
	case "list":
		var names []string
		for n, s := range scenarios {
			p := s.profile
			if p == "" {
				p = "open"
			}
			names = append(names, n+" "+p)
		}
		sort.Strings(names)
		for _, n := range names {
			fmt.Println(n)
		}
	default:
		fmt.Fprintln(os.Stderr, "usage: mqttaccept [-addr a] raw file | scenario name | list")
		os.Exit(2)
	}
}
