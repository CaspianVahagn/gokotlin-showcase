// loadgen hits one server with a fixed number of concurrent clients for a fixed time and reports requests per second.
//
//	go run ./tools/loadgen -url http://localhost:8080 -duration 10s -scenario articles
//
// Setup (not timed): register a user, log in and publish -articles articles with tags, so that the list has something to return.
// Scenarios: articles (GET /api/articles), login (POST /api/users/login), article (GET /api/articles/{slug}, authenticated).
package main

import (
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net/http"
	"os"
	"sort"
	"sync"
	"sync/atomic"
	"time"
)

func main() {
	base := flag.String("url", "http://localhost:8080", "base URL of the server")
	duration := flag.Duration("duration", 10*time.Second, "how long to send requests")
	workers := flag.Int("c", 16, "concurrent clients")
	scenario := flag.String("scenario", "articles", "articles | login | article")
	articles := flag.Int("articles", 30, "articles to create before the run")
	flag.Parse()

	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: *workers}}
	token, slug := setup(client, *base, *articles)

	var do func() (int, error)
	switch *scenario {
	case "articles":
		do = func() (int, error) { return get(client, *base+"/api/articles?limit=20", "") }
	case "article":
		do = func() (int, error) { return get(client, *base+"/api/articles/"+slug, token) }
	case "login":
		body := []byte(`{"user":{"email":"load@example.com","password":"secret"}}`)
		do = func() (int, error) { return post(client, *base+"/api/users/login", body) }
	default:
		fmt.Fprintln(os.Stderr, "unknown scenario", *scenario)
		os.Exit(2)
	}

	var okCount, failed atomic.Int64
	var mu sync.Mutex
	var latencies []time.Duration
	deadline := time.Now().Add(*duration)
	start := time.Now()
	var wg sync.WaitGroup
	for range *workers {
		wg.Add(1)
		go func() {
			defer wg.Done()
			local := make([]time.Duration, 0, 4096)
			for time.Now().Before(deadline) {
				t := time.Now()
				status, err := do()
				if err != nil || status != http.StatusOK {
					failed.Add(1)
					continue
				}
				local = append(local, time.Since(t))
				okCount.Add(1)
			}
			mu.Lock()
			latencies = append(latencies, local...)
			mu.Unlock()
		}()
	}
	wg.Wait()
	elapsed := time.Since(start)

	sort.Slice(latencies, func(i, j int) bool { return latencies[i] < latencies[j] })
	pct := func(p float64) time.Duration {
		if len(latencies) == 0 {
			return 0
		}
		return latencies[int(float64(len(latencies)-1)*p)]
	}
	fmt.Printf("scenario=%s clients=%d duration=%s requests=%d failed=%d rps=%.0f p50=%s p99=%s\n",
		*scenario, *workers, elapsed.Round(time.Millisecond), okCount.Load(), failed.Load(),
		float64(okCount.Load())/elapsed.Seconds(), pct(0.50), pct(0.99))
}

func setup(client *http.Client, base string, articles int) (token, slug string) {
	register := []byte(`{"user":{"username":"load","email":"load@example.com","password":"secret"}}`)
	if status, err := post(client, base+"/api/users", register); err != nil || (status != http.StatusCreated && status != http.StatusConflict) {
		fatal("register", status, err)
	}
	res, err := client.Post(base+"/api/users/login", "application/json", bytes.NewReader([]byte(`{"user":{"email":"load@example.com","password":"secret"}}`)))
	if err != nil {
		fatal("login", 0, err)
	}
	var user struct {
		Token string `json:"token"`
	}
	err = json.NewDecoder(res.Body).Decode(&user)
	_ = res.Body.Close()
	if err != nil {
		fatal("login body", res.StatusCode, err)
	}
	for i := range articles {
		body := fmt.Sprintf(`{"article":{"title":"Load article %d %d","description":"d","body":"b","tagList":["load","t%d"]}}`, i, time.Now().UnixNano(), i%5)
		req, _ := http.NewRequest(http.MethodPost, base+"/api/articles", bytes.NewReader([]byte(body)))
		req.Header.Set("Authorization", "Token "+user.Token)
		res, err := client.Do(req)
		if err != nil {
			fatal("create article", 0, err)
		}
		var created struct {
			Article struct {
				Slug string `json:"slug"`
			} `json:"article"`
		}
		_ = json.NewDecoder(res.Body).Decode(&created)
		_ = res.Body.Close()
		if res.StatusCode != http.StatusCreated {
			fatal("create article", res.StatusCode, nil)
		}
		slug = created.Article.Slug
	}
	return user.Token, slug
}

func get(client *http.Client, url, token string) (int, error) {
	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		return 0, err
	}
	if token != "" {
		req.Header.Set("Authorization", "Token "+token)
	}
	return do(client, req)
}

func post(client *http.Client, url string, body []byte) (int, error) {
	req, err := http.NewRequest(http.MethodPost, url, bytes.NewReader(body))
	if err != nil {
		return 0, err
	}
	req.Header.Set("Content-Type", "application/json")
	return do(client, req)
}

func do(client *http.Client, req *http.Request) (int, error) {
	res, err := client.Do(req)
	if err != nil {
		return 0, err
	}
	_, _ = io.Copy(io.Discard, res.Body)
	_ = res.Body.Close()
	return res.StatusCode, nil
}

func fatal(what string, status int, err error) {
	fmt.Fprintf(os.Stderr, "loadgen setup %s: status %d err %v\n", what, status, err)
	os.Exit(1)
}
