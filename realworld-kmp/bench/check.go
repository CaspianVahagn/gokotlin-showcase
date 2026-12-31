package main

import (
	"fmt"
	"net/http"
	"os"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
)

// What differs from program to program or from run to run: tokens, times and the values of /health.
var masks = []struct {
	pattern *regexp.Regexp
	mask    string
}{
	{regexp.MustCompile(`eyJ[\w-]+\.[\w-]+\.[\w-]+`), "<token>"},
	{regexp.MustCompile(`\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?Z`), "<time>"},
	{regexp.MustCompile(`"(?i)(uptime|version|lastCommitHash|lastCommitTime|dirtyBuild|revision|time)":("[^"]*"|true|false|[\d.]+)`), `"$1":<masked>`},
}

// The line end that Go's json.Encoder writes behind a value does not count: Ktor writes none.
func masked(answer []byte) string {
	for _, m := range masks {
		answer = m.pattern.ReplaceAll(answer, []byte(m.mask))
	}
	return strings.TrimRight(string(answer), "\n")
}

// check sends every measured request to every program, one at a time and from all clients at once, and compares the answers with
// those of the first program. The exit code is 1 when one differs.
func check(programs []program, clients int) {
	scenarios := []string{"articles", "article", "login", "refused", "invalid", "health", "openapi", "write", "edit"}
	expected := map[string]string{}
	different := false
	for _, p := range programs {
		s := launch(p)
		client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: clients}}
		token, slug := setup(client, s.base)
		for _, scenario := range scenarios {
			first, err := request(client, s.base, scenario, token, slug, 0, 0)
			if err != nil {
				fail(fmt.Sprintf("%s, %s: %v: %s", p.name, scenario, err, first))
			}
			answer := masked(first)
			if _, known := expected[scenario]; !known {
				expected[scenario] = answer
			} else if expected[scenario] != answer {
				different = true
				fmt.Fprintf(os.Stderr, "%s answers %s with\n%s\nand not with\n%s\n", p.name, scenario, answer, expected[scenario])
			}
			if scenario == "write" { // each request writes another article
				continue
			}
			var wrong atomic.Int64
			var wg sync.WaitGroup
			for w := range clients {
				wg.Go(func() {
					for i := range 50 {
						if got, err := request(client, s.base, scenario, token, slug, w, i); err != nil || masked(got) != answer {
							wrong.Add(1)
						}
					}
				})
			}
			wg.Wait()
			if n := wrong.Load(); n > 0 {
				different = true
				fmt.Fprintf(os.Stderr, "%s, %s: %d of %d answers under load differ from the first one\n", p.name, scenario, n, clients*50)
			}
		}
		s.stop()
	}
	if different {
		os.Exit(1)
	}
	fmt.Fprintf(os.Stderr, "%d programs give the same answers to %d requests (connections: %d)\n", len(programs), len(scenarios), connections)
}
