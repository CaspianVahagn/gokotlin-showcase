// bench measures servers of the Conduit API: start-up, and speed, CPU and memory under load. Linux only.
//
//	bench start -n 20 name=program...                        exec until the first answer of /health
//	bench load -scenario articles -rounds 4 name=program...  fresh process per run, warm-up, then the measured time
//	bench check name=program...                              the measured requests get the same answer from all programs
//	bench tables results.jsonl                               Markdown tables of the output of start and load
//
// Scenarios with the database: articles, article, login, write, edit (all clients change the same article). Without it: refused (401, a token with a wrong signature),
// invalid (422, a valid token and an article without a title), health, openapi.
//
// The database is in memory with one connection. -connections N puts it into a file in -dir and sets REALWORLD_CONNECTIONS=N.
//
// The programs run in turns, a different one first in each round. -cpus pins a server; pin bench itself to other cores with taskset.
// Output: one JSON object per run.
package main

import (
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

type program struct{ name, path string }

type server struct {
	cmd     *exec.Cmd
	files   string // the directory of the database file, or empty
	base    string
	started time.Duration
}

var (
	cpus        = ""
	port        = 28400
	connections = 0
	dir         = "/dev/shm"
)

func main() {
	if len(os.Args) < 2 {
		fail("usage: bench start|load|check|tables ...")
	}
	if os.Args[1] == "tables" {
		tables(os.Args[2:])
		return
	}
	fs := flag.NewFlagSet(os.Args[1], flag.ExitOnError)
	fs.StringVar(&cpus, "cpus", "", "cores of the server, as taskset -c takes them")
	fs.IntVar(&port, "port", port, "port of the server")
	n := fs.Int("n", 20, "start: runs per program")
	rounds := fs.Int("rounds", 4, "load: runs per program")
	scenario := fs.String("scenario", "articles", "load: articles | article | login | write | edit | refused | invalid | health | openapi")
	clients := fs.Int("c", 16, "load: clients at once")
	warm := fs.Duration("warm", 20*time.Second, "load: time before the measurement")
	warmOf := fs.String("warm-of", "", "load: another warm-up for some programs, as jvm=20s,other=5s")
	duration := fs.Duration("duration", 10*time.Second, "load: measured time")
	rate := fs.Float64("rate", 0, "load: requests per second of all clients together; 0 is as fast as they can")
	fs.IntVar(&connections, "connections", 0, "connections to a database file, REALWORLD_CONNECTIONS; 0 is one connection in memory")
	fs.StringVar(&dir, "dir", dir, "where the database file is, best a tmpfs")
	_ = fs.Parse(os.Args[2:])
	warmTimes := map[string]time.Duration{}
	for _, a := range strings.FieldsFunc(*warmOf, func(r rune) bool { return r == ',' }) {
		name, value, _ := strings.Cut(a, "=")
		d, err := time.ParseDuration(value)
		if err != nil {
			fail("-warm-of: " + err.Error())
		}
		warmTimes[name] = d
	}
	var programs []program
	for _, a := range fs.Args() {
		name, path, ok := strings.Cut(a, "=")
		if !ok {
			fail("not name=program: " + a)
		}
		programs = append(programs, program{name, path})
	}
	if os.Args[1] == "check" {
		check(programs, *clients)
		return
	}
	turns := *n
	if os.Args[1] == "load" {
		turns = *rounds
	}
	for i := range turns {
		for j := range programs {
			p := programs[(i+j)%len(programs)]
			switch os.Args[1] {
			case "start":
				s := launch(p)
				time.Sleep(300 * time.Millisecond)
				rss, _ := memory(s.cmd.Process.Pid)
				cpu := cpuTime(s.cmd.Process.Pid)
				print(map[string]any{"program": p.name, "start_ms": ms(s.started), "rss_mb": rss, "cpu_ms": ms(cpu), "stop_ms": ms(s.stop())})
			case "load":
				w, ok := warmTimes[p.name]
				if !ok {
					w = *warm
				}
				load(p, *scenario, *clients, w, *duration, *rate)
			default:
				fail("unknown command " + os.Args[1])
			}
		}
	}
}

// launch starts a program and waits for its first answer.
func launch(p program) *server {
	args := []string{p.path, "-port", strconv.Itoa(port)}
	files := ""
	env := slices.DeleteFunc(os.Environ(), func(v string) bool { return strings.HasPrefix(v, "REALWORLD_CONNECTIONS=") })
	if connections > 0 {
		var err error
		if files, err = os.MkdirTemp(dir, "realworld-bench-"); err != nil {
			fail(err.Error())
		}
		args = append(args, "-db", filepath.Join(files, "conduit.db"))
		env = append(env, "REALWORLD_CONNECTIONS="+strconv.Itoa(connections))
	}
	if cpus != "" {
		args = append([]string{"taskset", "-c", cpus}, args...)
	}
	s := &server{cmd: exec.Command(args[0], args[1:]...), files: files, base: "http://127.0.0.1:" + strconv.Itoa(port)}
	s.cmd.Env = env
	client := &http.Client{Transport: &http.Transport{DisableKeepAlives: true}}
	begin := time.Now()
	if err := s.cmd.Start(); err != nil {
		fail(p.name + ": " + err.Error())
	}
	running = s
	for {
		res, err := client.Get(s.base + "/health")
		if err == nil {
			_ = res.Body.Close()
			if res.StatusCode == http.StatusOK {
				s.started = time.Since(begin)
				return s
			}
		}
		if time.Since(begin) > 20*time.Second {
			fail(p.name + " does not answer")
		}
		time.Sleep(200 * time.Microsecond)
	}
}

// running is the server that fail stops.
var running *server

func (s *server) stop() time.Duration {
	begin := time.Now()
	_ = s.cmd.Process.Signal(syscall.SIGTERM)
	_ = s.cmd.Wait()
	took := time.Since(begin)
	if s.files != "" {
		_ = os.RemoveAll(s.files)
	}
	running = nil
	return took
}

func load(p program, scenario string, clients int, warm, duration time.Duration, rate float64) {
	s := launch(p)
	pid := s.cmd.Process.Pid
	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: clients}}
	token, slug := setup(client, s.base)
	idle, _ := memory(pid)

	var count atomic.Int64
	call := func(worker, i int) error {
		_, err := request(client, s.base, scenario, token, slug, worker, i)
		return err
	}
	begin := time.Now()
	from, end := begin.Add(warm), begin.Add(warm+duration)
	var mu sync.Mutex
	var latencies []time.Duration
	var failed atomic.Int64
	var wg sync.WaitGroup
	for w := range clients {
		wg.Add(1)
		go func() {
			defer wg.Done()
			var local []time.Duration
			for i := 0; ; i++ {
				if rate > 0 {
					due := begin.Add(time.Duration((float64(i) + float64(w)/float64(clients)) * float64(clients) / rate * float64(time.Second)))
					time.Sleep(time.Until(due))
				}
				t := time.Now()
				if !t.Before(end) {
					break
				}
				err := call(w, i)
				done := time.Now()
				count.Add(1)
				if err != nil {
					failed.Add(1)
				} else if !t.Before(from) && !done.After(end) {
					local = append(local, done.Sub(t))
				}
			}
			mu.Lock()
			latencies = append(latencies, local...)
			mu.Unlock()
		}()
	}

	// every half second: requests, CPU and memory; the first half second of the warm-up is the program still cold
	type sample struct {
		T   float64 `json:"t"`
		RPS float64 `json:"rps"`
		CPU float64 `json:"cpu"` // cores in use
		RSS float64 `json:"rss"`
	}
	var curve []sample
	const step = 500 * time.Millisecond
	lastCount, lastCPU, last := int64(0), cpuTime(pid), begin
	var cpuFrom, cpuEnd, ownFrom, ownEnd time.Duration
	peak, sum, n := 0.0, 0.0, 0
	for next := begin.Add(step); !next.After(end); next = next.Add(step) {
		time.Sleep(time.Until(next))
		now, c, cpu := time.Now(), count.Load(), cpuTime(pid)
		rss, _ := memory(pid)
		dt := now.Sub(last).Seconds()
		curve = append(curve, sample{round(now.Sub(begin).Seconds()), round(float64(c-lastCount) / dt), round((cpu - lastCPU).Seconds() / dt), rss})
		lastCount, lastCPU, last = c, cpu, now
		if !next.Before(from) {
			if cpuFrom == 0 {
				cpuFrom, ownFrom = cpu, cpuTime(os.Getpid())
			}
			cpuEnd, ownEnd = cpu, cpuTime(os.Getpid())
			sum, n = sum+rss, n+1
			peak = max(peak, rss)
		}
	}
	wg.Wait()
	_, high := memory(pid)
	s.stop()
	sort.Slice(latencies, func(i, j int) bool { return latencies[i] < latencies[j] })
	pct := func(q float64) float64 {
		if len(latencies) == 0 {
			return 0
		}
		return ms(latencies[int(float64(len(latencies)-1)*q)])
	}
	used := (cpuEnd - cpuFrom).Seconds()
	print(map[string]any{"program": p.name, "scenario": scenario, "clients": clients, "rate": rate, "failed": failed.Load(),
		"cpus": cpus, "connections": connections, "warm_s": warm.Seconds(), "duration_s": duration.Seconds(),
		// the cores that bench itself uses: near all of its cores, the result is the limit of bench and not of the server
		"client_cores": round((ownEnd - ownFrom).Seconds() / duration.Seconds()), "client_cpus": runtime.NumCPU(),
		"rps": round(float64(len(latencies)) / duration.Seconds()), "p50_ms": pct(.5), "p99_ms": pct(.99), "max_ms": pct(1),
		"cpu_cores": round(used / duration.Seconds()), "cpu_us_per_request": round(used * 1e6 / float64(max(len(latencies), 1))),
		"rss_before_mb": idle, "rss_mean_mb": round(sum / float64(max(n, 1))), "rss_peak_mb": peak, "rss_high_mb": high, "curve": curve})
}

func setup(client *http.Client, base string) (token, slug string) {
	const login = `{"user":{"username":"load","email":"load@example.com","password":"secret"}}`
	var user struct {
		User  struct{ Token string } // not in the answer of every server
		Token string
	}
	call(client, http.MethodPost, base+"/api/users", "", login, nil)
	body := call(client, http.MethodPost, base+"/api/users/login", "", `{"user":{"email":"load@example.com","password":"secret"}}`, nil)
	if err := json.Unmarshal(body, &user); err != nil {
		fail("login: " + err.Error())
	}
	if token = user.Token; token == "" {
		token = user.User.Token
	}
	// all articles in the same second: the lists are sorted by time, so their order would differ otherwise
	if left := time.Until(time.Now().Truncate(time.Second).Add(time.Second)); left < 500*time.Millisecond {
		time.Sleep(left)
	}
	for i := range 30 {
		var created struct{ Article struct{ Slug string } }
		call(client, http.MethodPost, base+"/api/articles", token, article(i%5, "Load article "+strconv.Itoa(i)), &created)
		slug = created.Article.Slug
	}
	if slug == "" || token == "" {
		fail("setup: no article or token")
	}
	return token, slug
}

func article(tag int, title string) string {
	return fmt.Sprintf(`{"article":{"title":"%s","description":"d","body":"b","tagList":["load","t%d"]}}`, title, tag)
}

func call(client *http.Client, method, url, token, body string, into any) []byte {
	status, answer, err := send(client, method, url, token, body)
	if err != nil || status >= 300 {
		fail(fmt.Sprintf("%s %s: status %d, %v: %s", method, url, status, err, answer))
	}
	if into != nil {
		if err := json.Unmarshal(answer, into); err != nil {
			fail(err.Error())
		}
	}
	return answer
}

func request(client *http.Client, base, scenario, token, slug string, worker, i int) ([]byte, error) {
	const login = `{"user":{"email":"load@example.com","password":"secret"}}`
	method, path, auth, body, want := http.MethodGet, "", "", "", http.StatusOK
	switch scenario {
	case "articles":
		path = "/api/articles?limit=20"
	case "article":
		path, auth = "/api/articles/"+slug, token
	case "login":
		method, path, body = http.MethodPost, "/api/users/login", login
	case "write":
		method, path, auth, body = http.MethodPost, "/api/articles", token, article(i%5, fmt.Sprintf("Written %d %d", worker, i))
		want = http.StatusCreated
	case "edit": // the same content each time, so that the answers can be compared; SQLite writes the row all the same
		method, path, auth, body = http.MethodPut, "/api/articles/"+slug, token, `{"article":{"description":"e","body":"edited"}}`
	case "refused":
		path, auth, want = "/api/user", wrongSignature(token), http.StatusUnauthorized
	case "invalid":
		method, path, auth, body, want = http.MethodPost, "/api/articles", token, article(1, ""), http.StatusUnprocessableEntity
	case "health":
		path = "/health"
	case "openapi":
		path = "/openapi.yaml"
	default:
		fail("unknown scenario " + scenario)
	}
	status, answer, err := send(client, method, base+path, auth, body)
	if err == nil && status != want {
		err = fmt.Errorf("status %d", status)
	}
	return answer, err
}

// wrongSignature changes one character in the middle of the signature.
func wrongSignature(token string) string {
	b := []byte(token)
	i := len(b) - 20
	if b[i] == 'A' {
		b[i] = 'B'
	} else {
		b[i] = 'A'
	}
	return string(b)
}

func send(client *http.Client, method, url, token, body string) (int, []byte, error) {
	req, err := http.NewRequest(method, url, bytes.NewReader([]byte(body)))
	if err != nil {
		return 0, nil, err
	}
	if token != "" {
		req.Header.Set("Authorization", "Token "+token)
	}
	if body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	res, err := client.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer res.Body.Close()
	answer, err := io.ReadAll(res.Body)
	return res.StatusCode, answer, err
}

// memory is the resident memory of a process now and at its highest, in MB.
func memory(pid int) (now, high float64) {
	status, _ := os.ReadFile(fmt.Sprintf("/proc/%d/status", pid))
	for line := range strings.Lines(string(status)) {
		f := strings.Fields(line)
		if len(f) == 3 && (f[0] == "VmRSS:" || f[0] == "VmHWM:") {
			kb, _ := strconv.ParseFloat(f[1], 64)
			if f[0] == "VmRSS:" {
				now = round(kb / 1024)
			} else {
				high = round(kb / 1024)
			}
		}
	}
	return now, high
}

// cpuTime is the user and system time of a process (the kernel counts in steps of 10 ms).
func cpuTime(pid int) time.Duration {
	stat, _ := os.ReadFile(fmt.Sprintf("/proc/%d/stat", pid))
	f := strings.Fields(string(stat[bytes.LastIndexByte(stat, ')')+1:]))
	if len(f) < 13 {
		return 0
	}
	user, _ := strconv.Atoi(f[11])
	system, _ := strconv.Atoi(f[12])
	return time.Duration(user+system) * 10 * time.Millisecond
}

func ms(d time.Duration) float64 { return round(d.Seconds() * 1000) }

func round(f float64) float64 { return float64(int64(f*100+0.5)) / 100 }

func print(v any) {
	line, _ := json.Marshal(v)
	fmt.Println(string(line))
}

func fail(text string) {
	if s := running; s != nil {
		s.stop()
	}
	fmt.Fprintln(os.Stderr, "bench: "+text)
	os.Exit(1)
}
