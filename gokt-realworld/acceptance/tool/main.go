// Command tool runs request scenarios against a Conduit API server and compares the transcript of each one
// with the recorded one.
//
//	tool run|record <program> <cases dir>
//
// Environment: ONLY=<regexp> selects cases, OUT=<dir> keeps the actual transcripts, JOBS sets the parallel cases,
// PORT_BASE the first port.
package main

import (
	"bufio"
	"bytes"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

type Step struct {
	Req        string            `json:"req,omitempty"`  // "METHOD /path"
	Body       *string           `json:"body,omitempty"` // request body
	Auth       string            `json:"auth,omitempty"` // variable holding a token: "Authorization: Token <it>"
	Headers    map[string]string `json:"headers,omitempty"`
	Save       map[string]string `json:"save,omitempty"`   // variable -> dotted JSON path in the response
	Raw        string            `json:"raw,omitempty"`    // bytes sent over TCP as they are
	Cut        bool              `json:"cut,omitempty"`    // close the write side after Raw: the request is cut off
	Ignore     bool              `json:"ignore,omitempty"` // the body differs per process: status and headers only
	Hash       bool              `json:"hash,omitempty"`   // keep length and SHA-256 of the body
	Sort       bool              `json:"sort,omitempty"`   // the order of the arrays is not fixed: sort them
	NoPause    bool              `json:"nopause,omitempty"`
	Sleep      int               `json:"sleep,omitempty"`      // milliseconds
	Parallel   [][]Step          `json:"parallel,omitempty"`   // every list is one client, all clients at once
	Unordered  bool              `json:"unordered,omitempty"`  // only the multiset of the responses is fixed
	Concurrent bool              `json:"concurrent,omitempty"` // ids depend on the order of arrival; set for parallel steps
}

type Case struct {
	About      string     `json:"about"`
	Documented string     `json:"documented,omitempty"` // why the port may answer something else; the original must still pass
	Secret     string     `json:"secret,omitempty"`
	Dump       string     `json:"dump,omitempty"`   // "ids" or "names": compare the database file afterwards
	Signal     string     `json:"signal,omitempty"` // "INT" instead of SIGTERM
	Cli        [][]string `json:"cli,omitempty"`    // command line cases: each list is one start of the program
	Steps      []Step     `json:"steps,omitempty"`
}

const defaultSecret = "acceptance-secret"

func main() {
	if len(os.Args) != 4 || (os.Args[1] != "run" && os.Args[1] != "record") {
		fmt.Fprintln(os.Stderr, "usage: tool run|record <program> <cases dir>")
		os.Exit(2)
	}
	record := os.Args[1] == "record"
	program, err := filepath.Abs(os.Args[2])
	if err != nil {
		fatal(err)
	}
	if st, err := os.Stat(program); err != nil || st.IsDir() || st.Mode()&0o111 == 0 {
		fatal(fmt.Errorf("not an executable program: %s", os.Args[2]))
	}
	dir := os.Args[3]
	files, _ := filepath.Glob(filepath.Join(dir, "*", "*.json"))
	sort.Strings(files)
	if only := os.Getenv("ONLY"); only != "" {
		re := regexp.MustCompile(only)
		var keep []string
		for _, f := range files {
			if re.MatchString(f) {
				keep = append(keep, f)
			}
		}
		files = keep
	}
	if len(files) == 0 {
		fatal(fmt.Errorf("no case found in %s", dir))
	}
	jobs := envInt("JOBS", 8)
	base := envInt("PORT_BASE", 18200)
	ports := make(chan int, jobs)
	for i := 0; i < jobs; i++ {
		ports <- base + i
	}
	results := make([]string, len(files))
	var wg sync.WaitGroup
	for i, f := range files {
		port := <-ports
		wg.Add(1)
		go func() {
			defer wg.Done()
			defer func() { ports <- port }()
			results[i] = runCase(program, f, port, record)
		}()
	}
	wg.Wait()
	passed, documented := 0, 0
	for i, r := range results {
		name, _ := filepath.Rel(dir, strings.TrimSuffix(files[i], ".json"))
		if r == "" {
			passed++
		} else if why := documentedReason(files[i]); why != "" && !record && os.Getenv("STRICT") == "" {
			documented++
			fmt.Printf("documented %s: %s\n", name, why)
		} else {
			fmt.Printf("FAIL %s: %s\n", name, r)
		}
	}
	verb := "passed"
	if record {
		verb = "recorded"
	}
	if documented > 0 {
		fmt.Printf("%d documented difference(s), STRICT=1 makes them fail\n", documented)
	}
	fmt.Printf("%d/%d %s\n", passed, len(files), verb)
	if passed+documented != len(files) {
		os.Exit(1)
	}
}

// documentedReason is the field "documented" of a case file.
func documentedReason(file string) string {
	var c Case
	if data, err := os.ReadFile(file); err != nil || json.Unmarshal(data, &c) != nil {
		return ""
	}
	return c.Documented
}

func fatal(err error) {
	fmt.Fprintln(os.Stderr, err)
	os.Exit(1)
}

func envInt(name string, def int) int {
	if n, err := strconv.Atoi(os.Getenv(name)); err == nil && n > 0 {
		return n
	}
	return def
}

// runCase returns "" when the case passed, else one line that says why not.
func runCase(program, file string, port int, record bool) string {
	data, err := os.ReadFile(file)
	if err != nil {
		return err.Error()
	}
	var c Case
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&c); err != nil {
		return "bad case file: " + err.Error()
	}
	if c.Secret == "" {
		c.Secret = defaultSecret
	}
	tmp, err := os.MkdirTemp("", "acceptance")
	if err != nil {
		return err.Error()
	}
	defer os.RemoveAll(tmp)
	var got string
	if c.Cli != nil {
		got, err = runCli(program, &c, tmp, port)
	} else {
		got, err = runServer(program, &c, tmp, port)
	}
	if out := os.Getenv("OUT"); out != "" {
		name := filepath.Base(filepath.Dir(file)) + "-" + strings.TrimSuffix(filepath.Base(file), ".json")
		_ = os.MkdirAll(out, 0o755)
		_ = os.WriteFile(filepath.Join(out, name+".txt"), []byte(got), 0o644)
	}
	if err != nil {
		return err.Error()
	}
	expected := strings.TrimSuffix(file, ".json") + ".expected"
	if record {
		if err := os.WriteFile(expected, []byte(got), 0o644); err != nil {
			return err.Error()
		}
		return ""
	}
	want, err := os.ReadFile(expected)
	if err != nil {
		return "no expected result: " + err.Error()
	}
	if string(want) == got {
		return ""
	}
	return firstDifference(string(want), got)
}

func firstDifference(want, got string) string {
	w, g := strings.Split(want, "\n"), strings.Split(got, "\n")
	step := ""
	for i := 0; i < len(w) || i < len(g); i++ {
		a, b := "<end>", "<end>"
		if i < len(w) {
			a = w[i]
		}
		if i < len(g) {
			b = g[i]
		}
		if strings.HasPrefix(a, "=== ") {
			step = a[4:]
		}
		if a != b {
			p := 0
			for p < len(a) && p < len(b) && a[p] == b[p] {
				p++
			}
			from := max(0, p-60)
			cut := func(s string) string {
				if len(s) <= from {
					return ""
				}
				return s[from:min(len(s), from+180)]
			}
			return fmt.Sprintf("line %d [%s]: expected %q, got %q", i+1, step, cut(a), cut(b))
		}
	}
	return "differs"
}

type server struct {
	cmd    *exec.Cmd
	output *syncBuffer
	done   chan struct{}
}

type syncBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuffer) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}

func (s *syncBuffer) String() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.String()
}

func start(program string, args []string) (*server, error) {
	s := &server{cmd: exec.Command(program, args...), output: &syncBuffer{}, done: make(chan struct{})}
	s.cmd.Stdout = s.output
	s.cmd.Stderr = s.output
	if err := s.cmd.Start(); err != nil {
		return nil, err
	}
	go func() { _ = s.cmd.Wait(); close(s.done) }()
	return s, nil
}

// stop signals the process this runner started and returns its exit code.
func (s *server) stop(sig os.Signal) int {
	_ = s.cmd.Process.Signal(sig)
	select {
	case <-s.done:
	case <-time.After(20 * time.Second):
		_ = s.cmd.Process.Kill()
		<-s.done
		return -99
	}
	return s.cmd.ProcessState.ExitCode()
}

func waitUp(s *server, port int) error {
	for i := 0; i < 500; i++ {
		select {
		case <-s.done:
			return fmt.Errorf("the program stopped at start: %q", s.output.String())
		default:
		}
		// The program's own log line comes first, so that a foreign server on the port is not taken for it.
		if strings.Contains(s.output.String(), "server started") {
			conn, err := net.DialTimeout("tcp", addr(port), time.Second)
			if err == nil {
				conn.Close()
				time.Sleep(20 * time.Millisecond)
				select {
				case <-s.done:
					return fmt.Errorf("the program stopped at start: %q", s.output.String())
				default:
					return nil
				}
			}
		}
		time.Sleep(20 * time.Millisecond)
	}
	return fmt.Errorf("the program did not listen on port %d", port)
}

func addr(port int) string { return "127.0.0.1:" + strconv.Itoa(port) }

func portFree(port int) error {
	l, err := net.Listen("tcp", ":"+strconv.Itoa(port))
	if err != nil {
		return fmt.Errorf("port %d is in use: %w", port, err)
	}
	return l.Close()
}

type runner struct {
	c      *Case
	port   int
	client *http.Client
	mu     sync.Mutex
	vars   map[string]string
}

func runServer(program string, c *Case, tmp string, port int) (string, error) {
	if err := portFree(port); err != nil {
		return "", err
	}
	args := []string{"-port", strconv.Itoa(port), "-jwt-secret", c.Secret}
	db := filepath.Join(tmp, "conduit.db")
	if c.Dump != "" {
		args = append(args, "-db", db)
	}
	s, err := start(program, args)
	if err != nil {
		return "", err
	}
	defer s.stop(syscall.SIGKILL)
	if err := waitUp(s, port); err != nil {
		return "", err
	}
	r := &runner{c: c, port: port, vars: map[string]string{}, client: &http.Client{
		Timeout:       30 * time.Second,
		Transport:     &http.Transport{DisableCompression: true, MaxIdleConnsPerHost: 64},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}
	var out strings.Builder
	concurrent := false
	for i := range c.Steps {
		st := &c.Steps[i]
		if st.Sleep > 0 {
			time.Sleep(time.Duration(st.Sleep) * time.Millisecond)
			continue
		}
		if st.Parallel != nil {
			concurrent = true
			fmt.Fprintf(&out, "=== %d parallel, %d clients\n", i+1, len(st.Parallel))
			texts := make([][]string, len(st.Parallel))
			var wg sync.WaitGroup
			gate := make(chan struct{})
			for k, list := range st.Parallel {
				wg.Add(1)
				go func() {
					defer wg.Done()
					<-gate
					for j := range list {
						list[j].Concurrent = true
						texts[k] = append(texts[k], r.step(&list[j]))
					}
				}()
			}
			close(gate)
			wg.Wait()
			var all []string
			for k := range texts {
				if st.Unordered {
					all = append(all, texts[k]...)
				} else {
					all = append(all, fmt.Sprintf("--- client %d\n%s", k+1, strings.Join(texts[k], "")))
				}
			}
			if st.Unordered {
				sort.Strings(all)
			}
			out.WriteString(strings.Join(all, ""))
			time.Sleep(1100 * time.Millisecond)
			continue
		}
		fmt.Fprintf(&out, "=== %d %s\n", i+1, st.Req)
		out.WriteString(r.step(st))
	}
	r.client.CloseIdleConnections()
	sig := os.Signal(syscall.SIGTERM)
	if c.Signal == "INT" {
		sig = os.Interrupt
	}
	code := s.stop(sig)
	fmt.Fprintf(&out, "=== exit code %d\n=== log\n", code)
	out.WriteString(normLog(s.output.String(), concurrent))
	if c.Dump != "" {
		d, err := dump(db, c.Dump)
		if err != nil {
			return out.String(), err
		}
		out.WriteString("=== database\n" + d)
	}
	return out.String(), nil
}

var placeholder = regexp.MustCompile(`\{\{([^{}]*)\}\}`)

// expand fills {{name}}, {{repeat:text:count}}, {{numbers:prefix:count}} and {{jwt:key=value,...}}.
func (r *runner) expand(s string) string {
	return placeholder.ReplaceAllStringFunc(s, func(m string) string {
		key := m[2 : len(m)-2]
		switch {
		case strings.HasPrefix(key, "repeat:"):
			p := strings.LastIndex(key, ":")
			n, _ := strconv.Atoi(key[p+1:])
			return strings.Repeat(key[len("repeat:"):p], n)
		case strings.HasPrefix(key, "numbers:"):
			p := strings.Split(key, ":")
			n, _ := strconv.Atoi(p[2])
			list := make([]string, n)
			for i := range list {
				list[i] = fmt.Sprintf(`"%s%04d"`, p[1], (i*7919)%n)
			}
			return strings.Join(list, ",")
		case strings.HasPrefix(key, "jwt:"):
			return r.token(key[len("jwt:"):])
		}
		r.mu.Lock()
		defer r.mu.Unlock()
		if v, ok := r.vars[key]; ok {
			return v
		}
		return m
	})
}

func b64(b []byte) string { return base64.RawURLEncoding.EncodeToString(b) }

// token builds a token from "key=value" pairs separated by ";": alg, secret, sig=bad|none, and the claims.
// exp, iat and nbf are seconds relative to now. Other claim values are JSON.
func (r *runner) token(spec string) string {
	header := map[string]any{"alg": "HS256", "typ": "JWT"}
	claims := map[string]any{}
	secret, sig := r.c.Secret, ""
	for _, kv := range strings.Split(spec, ";") {
		k, v, _ := strings.Cut(kv, "=")
		switch k {
		case "alg":
			header["alg"] = v
		case "secret":
			secret = v
		case "sig":
			sig = v
		case "exp", "iat", "nbf":
			n, err := strconv.ParseInt(v, 10, 64)
			if err != nil {
				claims[k] = v
			} else {
				claims[k] = time.Now().Unix() + n
			}
		default:
			claims[k] = json.RawMessage(v)
		}
	}
	h, _ := json.Marshal(header)
	p, _ := json.Marshal(claims)
	signing := b64(h) + "." + b64(p)
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(signing))
	sum := mac.Sum(nil)
	if sig == "bad" {
		sum[0] ^= 1
	}
	if sig == "none" {
		sum = nil
	}
	return signing + "." + b64(sum)
}

func (r *runner) step(st *Step) string {
	var out strings.Builder
	if st.Concurrent {
		fmt.Fprintf(&out, "> %s\n", st.Req)
	}
	if st.Raw != "" {
		out.Reset()
		return r.raw(st)
	}
	method, path, _ := strings.Cut(st.Req, " ")
	path = r.expand(path)
	var body io.Reader
	if st.Body != nil {
		body = strings.NewReader(r.expand(*st.Body))
	}
	req, err := http.NewRequest(method, "http://"+addr(r.port)+path, body)
	if err != nil {
		return "request error: " + err.Error() + "\n"
	}
	if st.Body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if st.Auth != "" {
		req.Header.Set("Authorization", "Token "+r.expand("{{"+st.Auth+"}}"))
	}
	for k, v := range st.Headers {
		if v == "" {
			req.Header.Del(k)
		} else {
			req.Header.Set(k, r.expand(v))
		}
	}
	resp, err := r.client.Do(req)
	if err != nil {
		return out.String() + "transport error\n"
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	r.save(st, data)
	out.WriteString(r.response(st, method, resp, data))
	if err != nil {
		out.WriteString("body read error\n")
	}
	if !st.Concurrent && !st.NoPause && method == "POST" &&
		(path == "/api/articles" || strings.HasSuffix(path, "/comments")) && resp.StatusCode == 201 {
		// Creation times have a resolution of one second and the lists are ordered by them.
		time.Sleep(1050 * time.Millisecond)
	}
	return out.String()
}

func (r *runner) raw(st *Step) string {
	head := ""
	if st.Concurrent {
		head = "> " + st.Req + "\n"
	}
	conn, err := net.DialTimeout("tcp", addr(r.port), 5*time.Second)
	if err != nil {
		return head + "dial error\n"
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(30 * time.Second))
	// A server may answer and close before it has read everything, so a write error is not the end.
	_, _ = conn.Write([]byte(r.expand(st.Raw)))
	if st.Cut {
		// Only for requests that are not complete: after a complete one, the end of the stream cancels
		// the request on the server, at a time that is not fixed.
		_ = conn.(*net.TCPConn).CloseWrite()
	}
	br := bufio.NewReader(conn)
	// Every response until the server closes: interim ones and those to pipelined requests too.
	out := head
	for n := 0; ; n++ {
		resp, err := http.ReadResponse(br, nil)
		if err != nil {
			if n == 0 {
				out += "no response\n"
			}
			return out
		}
		data, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		out += r.response(st, "RAW", resp, data)
	}
}

func (r *runner) save(st *Step, data []byte) {
	if len(st.Save) == 0 {
		return
	}
	var v any
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.UseNumber()
	_ = dec.Decode(&v)
	for name, path := range st.Save {
		cur := v
		for _, part := range strings.Split(path, ".") {
			m, _ := cur.(map[string]any)
			cur = m[part]
		}
		s := "missing-value"
		if cur != nil {
			s = fmt.Sprint(cur)
		}
		r.mu.Lock()
		r.vars[name] = s
		r.mu.Unlock()
	}
}

var (
	jwtPattern  = regexp.MustCompile(`eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+`)
	stampFields = regexp.MustCompile(`"createdAt":"([^"]*)","updatedAt":"([^"]*)"`)
	stampField  = regexp.MustCompile(`"(createdAt|updatedAt)":"[^"]*"`)
	digit       = regexp.MustCompile(`[0-9]`)
	idField     = regexp.MustCompile(`"id":[0-9]+`)
	healthVar   = regexp.MustCompile(`"(Version|Uptime|LastCommitHash|LastCommitTime)":"[^"]*"`)
	dirty       = regexp.MustCompile(`"DirtyBuild":(true|false)`)
)

func (r *runner) describeToken(t string) string {
	parts := strings.Split(t, ".")
	h, _ := base64.RawURLEncoding.DecodeString(parts[0])
	p, _ := base64.RawURLEncoding.DecodeString(parts[1])
	var claims map[string]any
	_ = json.Unmarshal(p, &claims)
	mac := hmac.New(sha256.New, []byte(r.c.Secret))
	mac.Write([]byte(parts[0] + "." + parts[1]))
	sig := "ok"
	if b64(mac.Sum(nil)) != parts[2] {
		sig = "BAD"
	}
	keys := make([]string, 0, len(claims))
	for k := range claims {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	iat, _ := claims["iat"].(float64)
	exp, _ := claims["exp"].(float64)
	age := float64(time.Now().Unix()) - iat
	name, _ := json.Marshal(claims["username"])
	return fmt.Sprintf("<jwt header=%s claims=%v user_id=%v username=%s lifetime=%.0f issuedNow=%t signature=%s>",
		h, keys, claims["user_id"], name, exp-iat, age > -5 && age < 300, sig)
}

func (r *runner) response(st *Step, method string, resp *http.Response, data []byte) string {
	var out strings.Builder
	fmt.Fprintf(&out, "%s %s\n", resp.Proto, resp.Status)
	var names []string
	for k := range resp.Header {
		if k != "Date" && k != "Content-Length" && !(st.Ignore && k == "Content-Disposition") {
			names = append(names, k)
		}
	}
	sort.Strings(names)
	for _, k := range names {
		fmt.Fprintf(&out, "%s: %s\n", k, strings.Join(resp.Header[k], ", "))
	}
	if resp.Close {
		out.WriteString("(connection close)\n")
	}
	if st.Ignore {
		out.WriteString("(body not compared)\n")
		return out.String()
	}
	if len(resp.TransferEncoding) > 0 {
		fmt.Fprintf(&out, "(transfer %s)\n", strings.Join(resp.TransferEncoding, ","))
	}
	s := string(data)
	s = jwtPattern.ReplaceAllStringFunc(s, r.describeToken)
	relations := ""
	if !st.Concurrent {
		for _, m := range stampFields.FindAllStringSubmatch(s, -1) {
			switch {
			case m[1] == m[2]:
				relations += "="
			case m[1] < m[2]:
				relations += "<"
			default:
				relations += ">"
			}
		}
	}
	s = stampField.ReplaceAllStringFunc(s, func(m string) string {
		p := strings.Index(m, `":"`)
		return m[:p+3] + digit.ReplaceAllString(m[p+3:], "D")
	})
	if st.Concurrent {
		s = idField.ReplaceAllString(s, `"id":0`)
	}
	if strings.Contains(s, `"Uptime"`) {
		s = healthVar.ReplaceAllString(s, `"$1":"<varies>"`)
		s = dirty.ReplaceAllString(s, `"DirtyBuild":<varies>`)
	}
	// Sorted after the normalisation, so that values that differ between runs do not decide the order.
	if st.Sort {
		s = sortArrays(s)
	}
	if st.Hash || len(s) > 6000 {
		out.WriteString(digest(s))
	} else {
		out.WriteString("\n" + s)
		if !strings.HasSuffix(s, "\n") {
			out.WriteString("(no newline)\n")
		}
	}
	// An array that is compared without its order has no order of time stamps either.
	if relations != "" && !st.Sort {
		fmt.Fprintf(&out, "(updatedAt against createdAt: %s)\n", relations)
	}
	return out.String()
}

func digest(s string) string {
	head := s
	if len(head) > 200 {
		head = head[:200]
	}
	return fmt.Sprintf("\nlength %d sha256 %x\nstarts %q\n", len(s), sha256.Sum256([]byte(s)), head)
}

// sortArrays orders the elements of every array by their text. The key order of objects is kept.
func sortArrays(s string) string {
	var walk func(raw json.RawMessage) string
	walk = func(raw json.RawMessage) string {
		t := bytes.TrimSpace(raw)
		if len(t) == 0 || (t[0] != '{' && t[0] != '[') {
			return string(t)
		}
		dec := json.NewDecoder(bytes.NewReader(t))
		_, _ = dec.Token()
		var items []string
		for dec.More() {
			key := ""
			if t[0] == '{' {
				k, _ := dec.Token()
				b, _ := json.Marshal(k)
				key = string(b) + ":"
			}
			var v json.RawMessage
			if dec.Decode(&v) != nil {
				return string(t)
			}
			items = append(items, key+walk(v))
		}
		if t[0] == '[' {
			sort.Strings(items)
			return "[" + strings.Join(items, ",") + "]"
		}
		return "{" + strings.Join(items, ",") + "}"
	}
	var v json.RawMessage
	if json.Unmarshal([]byte(s), &v) != nil {
		return s
	}
	return walk(v) + "\n"
}

var (
	logTime    = regexp.MustCompile(`"time":"[^"]*"`)
	logLatency = regexp.MustCompile(`"latency":"[^"]*"`)
	logIP      = regexp.MustCompile(`"ip":"[^"]*"`)
	logPort    = regexp.MustCompile(`"port":[0-9]+`)
	logStack   = regexp.MustCompile(`"stack":"(\\.|[^"\\])*"`)
	logBytes   = regexp.MustCompile(`"bytes":[0-9]+`)
	logVaries  = regexp.MustCompile(`"path":"(/health|/debug/[^"]*)".*`)
	logComment = regexp.MustCompile(`/comments/[0-9]+"`)
)

func normLog(s string, concurrent bool) string {
	lines := strings.Split(strings.TrimRight(s, "\n"), "\n")
	for i, l := range lines {
		l = logTime.ReplaceAllString(l, `"time":"<t>"`)
		l = logLatency.ReplaceAllString(l, `"latency":"<d>"`)
		l = logIP.ReplaceAllString(l, `"ip":"<ip>"`)
		l = logPort.ReplaceAllString(l, `"port":<port>`)
		l = logStack.ReplaceAllString(l, `"stack":"<stack>"`)
		if concurrent || logVaries.MatchString(l) {
			l = logBytes.ReplaceAllString(l, `"bytes":<n>`)
		}
		if concurrent {
			l = logComment.ReplaceAllString(l, `/comments/<n>"`)
		}
		if len(l) > 1000 {
			l = fmt.Sprintf("long line: length %d sha256 %x", len(l), sha256.Sum256([]byte(l)))
		}
		lines[i] = l
	}
	if concurrent {
		sort.Strings(lines)
	}
	return strings.Join(lines, "\n") + "\n"
}

// text shows a column with its storage class and its length in bytes, so that NULL, "" and embedded NULs differ.
func text(col string) string {
	return fmt.Sprintf("typeof(%[1]s)||' '||ifnull(length(cast(%[1]s as blob)),0)||' '||quote(%[1]s)", col)
}

func dump(db, mode string) (string, error) {
	var queries []string
	users := "users"
	if mode == "ids" {
		queries = []string{
			"select 'user', id, " + text("username") + ", " + text("email") + ", " + text("password") + ", " + text("bio") + ", " + text("image") + " from " + users + " order by id",
			"select 'follow', follower_id, followed_id from follows order by 2, 3",
			"select 'tag', id, " + text("name") + " from tags order by id",
			"select 'article', id, " + text("slug") + ", " + text("title") + ", " + text("description") + ", " + text("body") + ", author_id, updated_at > created_at from articles order by id",
			"select 'article_tag', article_id, tag_id from article_tags order by 2, 3",
			"select 'favorite', user_id, article_id from favorites order by 2, 3",
			"select 'comment', id, " + text("body") + ", article_id, author_id from comments order by id",
		}
	} else {
		queries = []string{
			"select 'user', username, email, password, quote(bio), quote(image) from users order by 2, 3",
			"select 'follow', a.username, b.username from follows f join users a on a.id=f.follower_id join users b on b.id=f.followed_id order by 2, 3",
			"select 'tag', name from tags order by 2",
			"select 'article', a.slug, a.title, a.description, a.body, u.username from articles a join users u on u.id=a.author_id order by 2",
			"select 'article_tag', a.slug, t.name from article_tags x join articles a on a.id=x.article_id join tags t on t.id=x.tag_id order by 2, 3",
			"select 'favorite', u.username, a.slug from favorites f join users u on u.id=f.user_id join articles a on a.id=f.article_id order by 2, 3",
			"select 'comment', a.slug, u.username, c.body from comments c join articles a on a.id=c.article_id join users u on u.id=c.author_id order by 2, 3, 4",
		}
	}
	queries = append([]string{"select 'schema', type, name, sql from sqlite_master order by type, name"}, queries...)
	var out strings.Builder
	for i, q := range queries {
		b, err := exec.Command("sqlite3", "-batch", db, q).CombinedOutput()
		if err != nil {
			return "", fmt.Errorf("sqlite3: %v: %s", err, b)
		}
		s := string(b)
		if i == 0 {
			s = fmt.Sprintf("schema sha256 %x\n", sha256.Sum256(b))
		} else if len(s) > 6000 {
			s = digest(s)
		}
		out.WriteString(s)
	}
	return out.String(), nil
}

// runCli starts the program with each argument list. {dir} is a directory for the case, {port} its port,
// {busy} a port that the runner keeps occupied. A program that stays up is stopped after its start line.
func runCli(program string, c *Case, dir string, port int) (string, error) {
	busy, err := net.Listen("tcp", ":"+strconv.Itoa(port+40))
	if err != nil {
		return "", fmt.Errorf("port %d is in use: %w", port+40, err)
	}
	defer busy.Close()
	rep := strings.NewReplacer("{dir}", dir, "{port}", strconv.Itoa(port), "{busy}", strconv.Itoa(port+40))
	var out strings.Builder
	for _, list := range c.Cli {
		args := make([]string, len(list))
		for i, a := range list {
			args[i] = rep.Replace(a)
		}
		if err := portFree(port); err != nil {
			return "", err
		}
		s, err := start(program, args)
		if err != nil {
			return "", err
		}
		code, stayed := 0, true
		for i := 0; i < 150; i++ {
			select {
			case <-s.done:
				stayed, code = false, s.cmd.ProcessState.ExitCode()
			default:
			}
			if !stayed {
				break
			}
			if strings.Contains(s.output.String(), "server started") && i > 10 {
				// A program that fails to listen says so right after its start line.
				select {
				case <-s.done:
					stayed, code = false, s.cmd.ProcessState.ExitCode()
				case <-time.After(400 * time.Millisecond):
				}
				break
			}
			time.Sleep(20 * time.Millisecond)
		}
		if stayed {
			code = s.stop(syscall.SIGTERM)
		}
		text := strings.ReplaceAll(s.output.String(), program, "<program>")
		text = strings.ReplaceAll(text, dir, "{dir}")
		text = strings.ReplaceAll(text, strconv.Itoa(port+40), "{busy}")
		text = strings.ReplaceAll(text, ":"+strconv.Itoa(port), ":{port}")
		fmt.Fprintf(&out, "=== start %s\nstayed up: %t\nexit code %d\n%s", strings.Join(list, " "), stayed, code, normLog(text, false))
	}
	return out.String(), nil
}
