package main

import (
	"crypto/sha256"
	"fmt"
	"math/rand/v2"
	"net"
	"net/url"
	"os"
	"sort"
	"strings"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
)

type scenario struct {
	profile string // "" or "auth"
	run     func()
}

var scenarios = map[string]scenario{}

func register(name string, run func())     { scenarios[name] = scenario{run: run} }
func registerAuth(name string, run func()) { scenarios[name] = scenario{profile: "auth", run: run} }

func runScenario(s scenario) {
	done := make(chan struct{})
	go func() {
		defer close(done)
		s.run()
	}()
	select {
	case <-done:
	case <-time.After(90 * time.Second):
		say("scenario timed out")
		os.Exit(1)
	}
}

func say(format string, a ...any) { fmt.Printf(format+"\n", a...) }

func sayErr(what string, err error) {
	if err != nil {
		say("%s: error", what)
	} else {
		say("%s: ok", what)
	}
}

// client is a paho 3.1.1 client with an inbox of everything it receives.
type client struct {
	c     mqtt.Client
	id    string
	inbox chan mqtt.Message
	net   net.Conn
}

type opt struct {
	keep       bool // clean session false
	user, pass string
	will       *willSpec
}

type willSpec struct {
	topic, payload string
	qos            byte
	retain         bool
}

func options(cl *client, o opt) *mqtt.ClientOptions {
	po := mqtt.NewClientOptions().AddBroker("tcp://" + *addr).SetClientID(cl.id).SetCleanSession(!o.keep).
		SetAutoReconnect(false).SetConnectTimeout(5 * time.Second).SetWriteTimeout(5 * time.Second).SetProtocolVersion(4)
	po.SetDefaultPublishHandler(func(_ mqtt.Client, m mqtt.Message) { cl.inbox <- m })
	po.SetCustomOpenConnectionFn(func(u *url.URL, _ mqtt.ClientOptions) (net.Conn, error) {
		c, err := net.DialTimeout("tcp", u.Host, 5*time.Second)
		cl.net = c
		return c, err
	})
	if o.user != "" {
		po.SetUsername(o.user).SetPassword(o.pass)
	}
	if o.will != nil {
		po.SetWill(o.will.topic, o.will.payload, o.will.qos, o.will.retain)
	}
	return po
}

func tryConnect(id string, o opt) (*client, bool, error) {
	cl := &client{id: id, inbox: make(chan mqtt.Message, 20000)}
	cl.c = mqtt.NewClient(options(cl, o))
	t := cl.c.Connect()
	if !t.WaitTimeout(6 * time.Second) {
		return cl, false, fmt.Errorf("connect timeout")
	}
	present := false
	if ct, ok := t.(*mqtt.ConnectToken); ok {
		present = ct.SessionPresent()
	}
	return cl, present, t.Error()
}

func connect(id string) *client { return connectWith(id, opt{}) }

func connectWith(id string, o opt) *client {
	cl, _, err := tryConnect(id, o)
	if err != nil {
		say("connect %s failed: %v", id, err)
		os.Exit(1)
	}
	return cl
}

func must(t mqtt.Token, what string) {
	if !t.WaitTimeout(10 * time.Second) {
		say("%s: timeout", what)
		return
	}
	if t.Error() != nil {
		say("%s: error %v", what, t.Error())
	}
}

func (cl *client) sub(filter string, qos byte) byte {
	t := cl.c.Subscribe(filter, qos, nil)
	must(t, "subscribe "+filter)
	time.Sleep(100 * time.Millisecond) // retained messages follow the SUBACK: let them pass before the next publish
	return t.(*mqtt.SubscribeToken).Result()[filter]
}

func (cl *client) unsub(filter string) { must(cl.c.Unsubscribe(filter), "unsubscribe "+filter) }

func (cl *client) pub(topic string, qos byte, retain bool, payload []byte) {
	must(cl.c.Publish(topic, qos, retain, payload), "publish "+topic)
}

func (cl *client) bye()  { cl.c.Disconnect(100) }
func (cl *client) kill() { cl.net.Close() } // the network connection goes away without a DISCONNECT

// take waits for n messages (at most 5 s between two), then collects what else comes within quiet.
func (cl *client) take(n int, quiet time.Duration) []mqtt.Message {
	var out []mqtt.Message
	for {
		d := quiet
		if len(out) < n {
			d = 5 * time.Second
		}
		select {
		case m := <-cl.inbox:
			out = append(out, m)
		case <-time.After(d):
			return out
		}
	}
}

func payloadText(p []byte) string {
	if len(p) <= 48 && isPrintable(p) {
		return fmt.Sprintf("%q", p)
	}
	return fmt.Sprintf("len=%d sha256=%x", len(p), sha256.Sum256(p))
}

func isPrintable(p []byte) bool {
	for _, b := range p {
		if b < 0x20 || b == 0x7f {
			return false
		}
	}
	return true
}

func line(m mqtt.Message) string {
	s := fmt.Sprintf("topic=%q qos=%d %s", m.Topic(), m.Qos(), payloadText(m.Payload()))
	if m.Retained() {
		s += " retained"
	}
	if m.Duplicate() {
		s += " dup"
	}
	return s
}

// show prints messages in the order they came.
func show(who string, ms []mqtt.Message) {
	say("%s received %d", who, len(ms))
	for _, m := range ms {
		say("  %s", line(m))
	}
}

// showSet prints messages sorted: the order between them is free.
func showSet(who string, ms []mqtt.Message) {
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

// random bytes that are the same on every run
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
