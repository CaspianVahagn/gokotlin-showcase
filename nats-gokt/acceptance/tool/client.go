package main

// Scenarios with the official Go client, nats.go.

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"math/rand/v2"
	"os"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/nats-io/nats.go"
)

const quiet = 300 * time.Millisecond

func say(format string, a ...any) { fmt.Printf(format+"\n", a...) }

// errs collects the asynchronous errors of a connection (permission violations and the like).
type errs struct {
	mu   sync.Mutex
	list []string
}

func (e *errs) add(s string) {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.list = append(e.list, s)
}

func (e *errs) take() []string {
	e.mu.Lock()
	defer e.mu.Unlock()
	l := e.list
	e.list = nil
	return l
}

func tryConnect(e *errs, opts ...nats.Option) (*nats.Conn, error) {
	base := []nats.Option{nats.NoReconnect(), nats.Timeout(5 * time.Second),
		nats.ErrorHandler(func(_ *nats.Conn, _ *nats.Subscription, err error) {
			if e != nil {
				e.add(err.Error())
			}
		})}
	return nats.Connect("nats://"+*addr, append(base, opts...)...)
}

func connect(opts ...nats.Option) *nats.Conn {
	c, err := tryConnect(nil, opts...)
	if err != nil {
		say("connect failed: %v", err)
		os.Exit(1)
	}
	return c
}

func flush(c *nats.Conn) {
	if err := c.FlushTimeout(5 * time.Second); err != nil {
		say("flush: %v", err)
	}
}

type box struct {
	s  *nats.Subscription
	ch chan *nats.Msg
}

func sub(c *nats.Conn, subject, queue string) *box {
	b := &box{ch: make(chan *nats.Msg, 30000)}
	var err error
	if queue == "" {
		b.s, err = c.ChanSubscribe(subject, b.ch)
	} else {
		b.s, err = c.ChanQueueSubscribe(subject, queue, b.ch)
	}
	if err != nil {
		say("subscribe %q: %v", subject, err)
	}
	flush(c)
	return b
}

func (b *box) take(n int, q time.Duration) []*nats.Msg {
	var out []*nats.Msg
	for {
		d := q
		if len(out) < n {
			d = 5 * time.Second
		}
		select {
		case m := <-b.ch:
			out = append(out, m)
		case <-time.After(d):
			return out
		}
	}
}

func text48(p []byte) string {
	if len(p) <= 48 {
		return strconv.Quote(string(p))
	}
	return fmt.Sprintf("len=%d sha256=%x", len(p), sha256.Sum256(p))
}

func line(m *nats.Msg) string {
	s := fmt.Sprintf("subject=%q %s", m.Subject, text48(m.Data))
	if m.Reply != "" {
		if strings.HasPrefix(m.Reply, "_INBOX.") {
			s += " reply=<inbox>"
		} else {
			s += fmt.Sprintf(" reply=%q", m.Reply)
		}
	}
	var keys []string
	for k := range m.Header {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		s += fmt.Sprintf(" header[%q]=%q", k, m.Header[k])
	}
	return s
}

func show(who string, ms []*nats.Msg) {
	say("%s received %d", who, len(ms))
	for _, m := range ms {
		say("  %s", line(m))
	}
}

func showSet(who string, ms []*nats.Msg) {
	var l []string
	for _, m := range ms {
		l = append(l, line(m))
	}
	sort.Strings(l)
	say("%s received %d (as a set)", who, len(l))
	for _, s := range l {
		say("  %s", s)
	}
}

func blob(n int, seed uint64) []byte {
	r := rand.New(rand.NewPCG(seed, 7))
	b := make([]byte, n)
	for i := range b {
		b[i] = byte(r.Uint32())
	}
	return b
}

func dataLines(name string) []string {
	src, err := os.ReadFile(*dataDir + "/" + name)
	if err != nil {
		say("missing data file %s", name)
		os.Exit(1)
	}
	var out []string
	for _, l := range strings.Split(string(src), "\n") {
		if l != "" && !strings.HasPrefix(l, "# ") {
			out = append(out, l)
		}
	}
	return out
}

func init() {
	register("payload-sizes", payloadSizes)
	register("unicode-subjects", unicodeSubjects)
	register("wildcard-matrix", wildcardMatrix)
	register("queue-groups", queueGroups)
	register("request-reply", requestReply)
	register("headers", headers)
	register("auto-unsubscribe", autoUnsubscribe)
	register("publisher-order", publisherOrder)
	register("many-clients", manyClients)
	register("echo", echo)
	register("drain", drain)
	register("monitoring-free", statsClient)
	registerWith("auth", "auth-users", authUsers)
	registerWith("token", "auth-token", authToken)
	registerWith("limits", "limits-client", limitsClient)
	registerWith("keepalive", "keepalive-client", keepaliveClient)
}

func payloadSizes() {
	c, p := connect(), connect()
	b := sub(c, "size.*", "")
	say("max payload of the server: %d", p.MaxPayload())
	for _, n := range []int{0, 1, 2, 4095, 4096, 4097, 32767, 32768, 65536, 262144, 1048575, 1048576, 1048577, 2 << 20} {
		data := blob(n, uint64(n))
		err := p.Publish("size."+strconv.Itoa(n), data)
		if err != nil {
			say("size %d: publish refused: %v", n, err)
			continue
		}
		flush(p)
		ms := b.take(1, 30*time.Millisecond)
		say("size %d: delivered %d, intact %v", n, len(ms), len(ms) == 1 && string(ms[0].Data) == string(data))
	}
	// several large ones back to back
	for i := range 20 {
		p.Publish("size.burst", blob(500000, uint64(i)))
	}
	flush(p)
	ms := b.take(20, quiet)
	ok := len(ms) == 20
	for i, m := range ms {
		ok = ok && string(m.Data) == string(blob(500000, uint64(i)))
	}
	say("burst of 20 x 500000 bytes: received %d, intact and in order %v", len(ms), ok)
	c.Close()
	p.Close()
}

func unicodeSubjects() {
	c, p := connect(), connect()
	subjects := []string{"räume.küche.°C", "日本.東京", "emoji.😀", "Case.Sensitive", "nfc.é", "dash-and_under.1", "$dollar.x", "sys.$x", "long." + strings.Repeat("é", 1000)}
	all := sub(c, ">", "")
	var each []*box
	for _, s := range subjects {
		each = append(each, sub(c, s, ""))
	}
	for _, s := range subjects {
		p.Publish(s, []byte("to "+strconv.Itoa(len(s))))
	}
	p.Publish("case.sensitive", []byte("lower"))
	p.Publish("nfc.e\u0301", []byte("decomposed"))
	flush(p)
	ms := all.take(len(subjects)+2, quiet)
	say("> received %d", len(ms))
	for _, m := range ms {
		say("  %s", text48([]byte(m.Subject+" "+string(m.Data))))
	}
	for i, b := range each {
		say("subscription %d received %d", i, len(b.take(1, 100*time.Millisecond)))
	}
	c.Close()
	p.Close()
}

func wildcardMatrix() {
	var filters, subjects []string
	for _, l := range dataLines("wildcards.txt") {
		kind, v, _ := strings.Cut(l, " ")
		if kind == "filter" {
			filters = append(filters, v)
		} else {
			subjects = append(subjects, v)
		}
	}
	c, p := connect(), connect()
	var boxes []*box
	for _, f := range filters {
		boxes = append(boxes, sub(c, f, ""))
	}
	for _, s := range subjects {
		p.Publish(s, []byte(s))
	}
	flush(p)
	flush(c)
	time.Sleep(quiet)
	for i, f := range filters {
		var got []string
		for len(boxes[i].ch) > 0 {
			got = append(got, strconv.Quote((<-boxes[i].ch).Subject))
		}
		sort.Strings(got)
		say("%q matches %d: %s", f, len(got), strings.Join(got, " "))
	}
	c.Close()
	p.Close()
}

// group counts what the members of a queue group received: every payload exactly once.
func group(name string, members []*box, want int) {
	seen := map[string]int{}
	total := 0
	deadline := time.Now().Add(5 * time.Second)
	idle := time.Now()
	for time.Now().Before(deadline) {
		got := false
		for _, b := range members {
			select {
			case m := <-b.ch:
				seen[string(m.Data)]++
				total++
				got = true
			default:
			}
		}
		if got {
			idle = time.Now()
			continue
		}
		if total >= want && time.Since(idle) > quiet {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	once := len(seen) == want
	for _, n := range seen {
		once = once && n == 1
	}
	say("%s: %d deliveries for %d messages, each exactly once: %v", name, total, want, once)
}

func queueGroups() {
	var conns []*nats.Conn
	nc := func() *nats.Conn {
		c := connect()
		conns = append(conns, c)
		return c
	}
	var red, blue, wild []*box
	for range 4 {
		red = append(red, sub(nc(), "jobs.*", "red"))
	}
	for range 2 {
		blue = append(blue, sub(nc(), "jobs.*", "blue"))
	}
	wild = append(wild, sub(nc(), "jobs.>", "red"), sub(nc(), "jobs.1", "green"))
	plain := sub(nc(), "jobs.*", "")
	p := nc()
	publish := func(from, to int) {
		for i := from; i < to; i++ {
			p.Publish("jobs."+strconv.Itoa(i%3), []byte(strconv.Itoa(i)))
		}
		flush(p)
	}
	publish(0, 900)
	// the group "red" has members on jobs.* and on jobs.>: one delivery per message over all of them
	group("red", append(append([]*box{}, red...), wild[0]), 900)
	group("blue", blue, 900)
	group("plain", []*box{plain}, 900)
	say("green (jobs.1 only): %d", len(wild[1].take(300, quiet)))
	red[0].s.Unsubscribe()
	red[1].s.Unsubscribe()
	wild[0].s.Unsubscribe()
	blue[0].s.Unsubscribe()
	for _, b := range []*box{red[0], red[1], wild[0], blue[0]} {
		for len(b.ch) > 0 {
			<-b.ch
		}
	}
	for _, c := range conns {
		flush(c)
	}
	publish(900, 1200)
	group("red after unsubscribe", red[2:], 300)
	group("blue after unsubscribe", blue[1:], 300)
	for _, c := range conns {
		c.Close()
	}
}

func requestReply() {
	s1, s2, c := connect(), connect(), connect()
	for i, s := range []*nats.Conn{s1, s2} {
		s.QueueSubscribe("svc.*", "workers", func(m *nats.Msg) {
			r := nats.NewMsg(m.Reply)
			r.Data = append([]byte("re: "), m.Data...)
			if m.Subject == "svc.head" {
				r.Header.Set("Answered", "yes")
			}
			if m.Subject != "svc.silent" {
				m.RespondMsg(r)
			}
		})
		_ = i
		flush(s)
	}
	right := 0
	for i := range 200 {
		m, err := c.Request("svc.echo", []byte(strconv.Itoa(i)), 3*time.Second)
		if err == nil && string(m.Data) == "re: "+strconv.Itoa(i) {
			right++
		}
	}
	say("%d of 200 requests answered", right)
	m, err := c.Request("svc.head", []byte("h"), 3*time.Second)
	if err == nil {
		show("reply with header", []*nats.Msg{{Subject: "x", Data: m.Data, Header: m.Header}})
	}
	m, err = c.Request("svc.big", blob(900000, 3), 3*time.Second)
	say("large request: %v, reply %d bytes", err, len(dataOf(m)))
	_, err = c.Request("svc.silent", nil, 400*time.Millisecond)
	say("request without an answer: %v", err)
	_, err = c.Request("nobody.home", []byte("?"), 3*time.Second)
	say("request without responders: %v", err)
	say("is no-responders: %v", errors.Is(err, nats.ErrNoResponders))
	var wg sync.WaitGroup
	var mu sync.Mutex
	parallel := 0
	for i := range 100 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			m, err := c.Request("svc.p", []byte(strconv.Itoa(i)), 5*time.Second)
			if err == nil && string(m.Data) == "re: "+strconv.Itoa(i) {
				mu.Lock()
				parallel++
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	say("%d of 100 parallel requests answered by their own reply", parallel)
	old := connect(nats.UseOldRequestStyle())
	m, err = old.Request("svc.old", []byte("old style"), 3*time.Second)
	say("old request style: %q %v", dataOf(m), err)
	_, err = old.Request("nobody.home", nil, 3*time.Second)
	say("old style without responders: %v", err)
	for _, x := range []*nats.Conn{s1, s2, c, old} {
		x.Close()
	}
}

func dataOf(m *nats.Msg) []byte {
	if m == nil {
		return nil
	}
	return m.Data
}

func headers() {
	c, p := connect(), connect()
	b := sub(c, "h.*", "")
	plain := connect(nats.Name("plain"))
	m := nats.NewMsg("h.a")
	m.Header.Add("Key", "one")
	m.Header.Add("Key", "two")
	m.Header.Set("Unicode", "Grüße 日本")
	m.Header.Set("Empty", "")
	m.Header.Set("lower-case", "kept")
	m.Header.Set("Long", strings.Repeat("v", 5000))
	m.Data = []byte("body")
	m.Reply = "h.reply.to"
	err := p.PublishMsg(m)
	say("publish: %v", err)
	m2 := nats.NewMsg("h.b")
	m2.Header.Set("Only", "headers")
	p.PublishMsg(m2)
	flush(p)
	show("subscriber", b.take(2, quiet))
	plain.Close()
	c.Close()
	p.Close()
}

func autoUnsubscribe() {
	c, p := connect(), connect()
	b := sub(c, "au", "")
	b.s.AutoUnsubscribe(3)
	flush(c)
	other := sub(c, "au", "")
	for i := range 10 {
		p.Publish("au", []byte(strconv.Itoa(i)))
	}
	flush(p)
	show("limited to 3", b.take(3, quiet))
	say("unlimited received %d", len(other.take(10, quiet)))
	say("limited still valid: %v", b.s.IsValid())
	q1 := sub(c, "auq", "g")
	q2 := sub(c, "auq", "g")
	q1.s.AutoUnsubscribe(5)
	flush(c)
	for i := range 40 {
		p.Publish("auq", []byte(strconv.Itoa(i)))
	}
	flush(p)
	time.Sleep(quiet)
	say("queue member limited to 5: at most 5: %v, both together %d", len(q1.ch) <= 5, len(q1.ch)+len(q2.ch))
	c.Close()
	p.Close()
}

func publisherOrder() {
	const pubs, n = 8, 2000
	c := connect()
	b := sub(c, "order.*", "")
	var wg sync.WaitGroup
	for i := range pubs {
		p := connect()
		wg.Add(1)
		go func() {
			defer wg.Done()
			for k := range n {
				p.Publish("order."+strconv.Itoa(i), []byte(strconv.Itoa(k)))
			}
			flush(p)
			p.Close()
		}()
	}
	wg.Wait()
	ms := b.take(pubs*n, quiet)
	next := map[string]int{}
	ordered := true
	for _, m := range ms {
		k, _ := strconv.Atoi(string(m.Data))
		ordered = ordered && k == next[m.Subject]
		next[m.Subject] = k + 1
	}
	say("received %d of %d, order per publisher kept: %v", len(ms), pubs*n, ordered)
	c.Close()
}

func manyClients() {
	const n = 300
	cs := make([]*nats.Conn, n)
	bs := make([]*box, n)
	all := make([]*box, n)
	var wg sync.WaitGroup
	for i := range n {
		wg.Add(1)
		go func() {
			defer wg.Done()
			cs[i] = connect()
			bs[i] = sub(cs[i], "crowd."+strconv.Itoa(i), "")
			all[i] = sub(cs[i], "crowd.all", "")
		}()
	}
	wg.Wait()
	for i := range n {
		wg.Add(1)
		go func() {
			defer wg.Done()
			cs[i].Publish("crowd."+strconv.Itoa((i+1)%n), []byte(strconv.Itoa(i)))
			flush(cs[i])
		}()
	}
	wg.Wait()
	p := connect()
	p.Publish("crowd.all", []byte("to all"))
	flush(p)
	right := 0
	for i := range n {
		x := bs[i].take(1, 10*time.Millisecond)
		y := all[i].take(1, 10*time.Millisecond)
		if len(x) == 1 && string(x[0].Data) == strconv.Itoa((i+n-1)%n) && len(y) == 1 {
			right++
		}
		cs[i].Close()
	}
	say("%d of %d clients got exactly their messages", right, n)
	p.Close()
}

func echo() {
	for _, no := range []bool{false, true} {
		var opts []nats.Option
		if no {
			opts = append(opts, nats.NoEcho())
		}
		c, other := connect(opts...), connect()
		b := sub(c, "echo", "")
		c.Publish("echo", []byte("own"))
		flush(c)
		other.Publish("echo", []byte("other"))
		flush(other)
		show(fmt.Sprintf("no echo %v", no), b.take(1, quiet))
		c.Close()
		other.Close()
	}
}

func drain() {
	c, p := connect(), connect()
	var mu sync.Mutex
	got := 0
	s, _ := c.Subscribe("dr", func(*nats.Msg) {
		mu.Lock()
		got++
		mu.Unlock()
	})
	flush(c)
	for range 5000 {
		p.Publish("dr", []byte("x"))
	}
	flush(p)
	flush(c)
	err := s.Drain()
	time.Sleep(time.Second)
	mu.Lock()
	say("drain: %v, handled %d of 5000", err, got)
	mu.Unlock()
	err = c.Drain()
	time.Sleep(500 * time.Millisecond)
	say("connection drain: %v, closed %v", err, c.IsClosed())
	p.Close()
}

func statsClient() {
	c := connect(nats.Name("näme with space"))
	say("server name given %v, version given %v, client id given %v", c.ConnectedServerId() != "", c.ConnectedServerVersion() != "", func() bool { _, err := c.GetClientID(); return err == nil }())
	say("headers supported %v", c.HeadersSupported())
	rtt, err := c.RTT()
	say("round trip: %v, error %v", rtt > 0, err)
	b := sub(c, "st", "")
	c.Publish("st", []byte("x"))
	flush(c)
	b.take(1, quiet)
	st := c.Stats()
	say("in %d out %d", st.InMsgs, st.OutMsgs)
	c.Close()
}

func authUsers() {
	try := func(what string, opts ...nats.Option) {
		c, err := tryConnect(nil, opts...)
		if err != nil {
			say("%s: refused: %v", what, err)
			return
		}
		say("%s: allowed", what)
		c.Close()
	}
	try("alice", nats.UserInfo("alice", "secret"))
	try("bob", nats.UserInfo("bob", "pw"))
	try("wrong password", nats.UserInfo("alice", "nope"))
	try("unknown user", nats.UserInfo("eve", "secret"))
	try("no credentials")
	try("token instead", nats.Token("secret"))

	var ae, be errs
	a, err := tryConnect(&ae, nats.UserInfo("alice", "secret"))
	b, err2 := tryConnect(&be, nats.UserInfo("bob", "pw"))
	if err != nil || err2 != nil {
		say("connect failed %v %v", err, err2)
		return
	}
	all := sub(b, ">", "")
	ok := sub(a, "orders.*", "")
	sub(a, "orders.secret", "")
	sub(a, "other.x", "")
	time.Sleep(quiet)
	show5 := ae.take()
	sort.Strings(show5)
	for _, e := range show5 {
		say("alice: %s", e)
	}
	a.Publish("orders.new", []byte("allowed"))
	a.Publish("orders.secret", []byte("denied"))
	a.Publish("payments.new", []byte("denied"))
	flush(a)
	time.Sleep(quiet)
	for _, e := range ae.take() {
		say("alice: %s", e)
	}
	showSet("bob", all.take(1, quiet))
	b.Publish("orders.secret", []byte("secret from bob"))
	b.Publish("orders.public", []byte("public from bob"))
	flush(b)
	showSet("alice orders.*", ok.take(2, quiet))
	// request and reply over the inbox of the restricted user
	b.Subscribe("orders.ask", func(m *nats.Msg) { m.Respond([]byte("answer")) })
	flush(b)
	m, err := a.Request("orders.ask", nil, 3*time.Second)
	say("request of alice: %q %v", dataOf(m), err)
	a.Close()
	b.Close()
}

func authToken() {
	try := func(what string, opts ...nats.Option) {
		c, err := tryConnect(nil, opts...)
		if err != nil {
			say("%s: refused: %v", what, err)
			return
		}
		b := sub(c, "t", "")
		c.Publish("t", []byte("x"))
		say("%s: allowed, own message %d", what, len(b.take(1, quiet)))
		c.Close()
	}
	try("token", nats.Token("s3cr3t"))
	try("token in the url", nats.UserInfo("", ""), nats.Token("s3cr3t"))
	try("wrong token", nats.Token("s3cr3T"))
	try("no token")
	try("user and password", nats.UserInfo("s3cr3t", "s3cr3t"))
}

func limitsClient() {
	var e errs
	a, _ := tryConnect(&e)
	say("max payload %d", a.MaxPayload())
	b := sub(a, "l", "")
	say("64 bytes: %v", a.Publish("l", blob(64, 1)))
	say("65 bytes: %v", a.Publish("l", blob(65, 1)))
	flush(a)
	say("delivered %d", len(b.take(1, quiet)))
	second := connect()
	third, err := tryConnect(nil)
	// the server refuses before the client has written: which error the client reports depends on timing
	say("third connection refused: %v", err != nil)
	if third != nil {
		third.Close()
	}
	sub(a, "l2", "")
	sub(a, "l3", "")
	time.Sleep(quiet)
	for _, x := range e.take() {
		say("async: %s", x)
	}
	second.Close()
	time.Sleep(quiet)
	again, err := tryConnect(nil)
	say("after one closed: %v", err)
	if again != nil {
		again.Close()
	}
	a.Close()
}

func keepaliveClient() {
	c := connect()
	b := sub(c, "k", "")
	time.Sleep(1500 * time.Millisecond)
	c.Publish("k", []byte("still here"))
	show("client that answers pings", b.take(1, quiet))
	say("connected %v", c.IsConnected())
	c.Close()
}
