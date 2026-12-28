package main

// MQTT 5.0 scenarios with paho.golang.

import (
	"context"
	"fmt"
	"net"
	"sort"
	"strings"
	"time"

	"github.com/eclipse/paho.golang/paho"
)

type client5 struct {
	c       *paho.Client
	net     net.Conn
	inbox   chan *paho.Publish
	connack *paho.Connack
}

func ctx() context.Context {
	c, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	_ = cancel
	return c
}

func connect5(id string, mod func(*paho.Connect)) (*client5, error) {
	nc, err := net.DialTimeout("tcp", *addr, 5*time.Second)
	if err != nil {
		return nil, err
	}
	cl := &client5{net: nc, inbox: make(chan *paho.Publish, 1000)}
	cl.c = paho.NewClient(paho.ClientConfig{Conn: nc, PacketTimeout: 8 * time.Second,
		OnPublishReceived: []func(paho.PublishReceived) (bool, error){func(p paho.PublishReceived) (bool, error) {
			cl.inbox <- p.Packet
			return true, nil
		}}})
	cp := &paho.Connect{ClientID: id, CleanStart: true, KeepAlive: 60}
	if mod != nil {
		mod(cp)
	}
	cl.connack, err = cl.c.Connect(ctx(), cp)
	return cl, err
}

func c5(id string, mod func(*paho.Connect)) *client5 {
	cl, err := connect5(id, mod)
	if err != nil {
		say("connect %s failed: %v", id, err)
	}
	return cl
}

func (cl *client5) sub(opts ...paho.SubscribeOptions) {
	a, err := cl.c.Subscribe(ctx(), &paho.Subscribe{Subscriptions: opts})
	if a == nil {
		say("subscribe: %v", err)
		return
	}
	say("suback %v", a.Reasons)
	time.Sleep(100 * time.Millisecond)
}

func (cl *client5) pub(p *paho.Publish) {
	r, err := cl.c.Publish(ctx(), p)
	switch {
	case p.QoS == 0:
		sayErrIf("publish", err)
	case r == nil:
		say("publish %q: no answer", p.Topic)
	case r.ReasonCode != 0:
		say("publish %q: reason 0x%02x", p.Topic, r.ReasonCode)
	default:
		say("publish %q: reason 0x00", p.Topic)
	}
}

func sayErrIf(what string, err error) {
	if err != nil {
		say("%s: error", what)
	}
}

func (cl *client5) take(n int, q time.Duration) []*paho.Publish {
	var out []*paho.Publish
	for {
		d := q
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

func line5(m *paho.Publish) string {
	s := fmt.Sprintf("topic=%q qos=%d %s", m.Topic, m.QoS, payloadText(m.Payload))
	if m.Retain {
		s += " retained"
	}
	if p := m.Properties; p != nil {
		if p.ContentType != "" {
			s += fmt.Sprintf(" content-type=%q", p.ContentType)
		}
		if p.ResponseTopic != "" {
			s += fmt.Sprintf(" response-topic=%q", p.ResponseTopic)
		}
		if p.CorrelationData != nil {
			s += " correlation=" + payloadText(p.CorrelationData)
		}
		if p.PayloadFormat != nil {
			s += fmt.Sprintf(" format=%d", *p.PayloadFormat)
		}
		if p.MessageExpiry != nil {
			s += fmt.Sprintf(" expiry=%d", *p.MessageExpiry)
		}
		if p.SubscriptionIdentifier != nil {
			s += fmt.Sprintf(" subscription-id=%d", *p.SubscriptionIdentifier)
		}
		for _, u := range p.User {
			s += fmt.Sprintf(" user[%q]=%q", u.Key, u.Value)
		}
	}
	return s
}

func show5(who string, ms []*paho.Publish) {
	say("%s received %d", who, len(ms))
	for _, m := range ms {
		say("  %s", line5(m))
	}
}

func u32(v uint32) *uint32 { return &v }
func u8(v byte) *byte      { return &v }

func init() {
	register("v5-properties", properties5)
	register("v5-request-reply", requestReply5)
	register("v5-options", options5)
	register("v5-expiry", expiry5)
	register("v5-session", session5)
	register("v5-shared", shared5)
	registerAuth("v5-auth", auth5)
}

func properties5() {
	s := c5("p5-sub", nil)
	s.sub(paho.SubscribeOptions{Topic: "p5/#", QoS: 2})
	p := c5("p5-pub", nil)
	for q := byte(0); q <= 2; q++ {
		p.pub(&paho.Publish{Topic: fmt.Sprintf("p5/%d", q), QoS: q, Payload: blob(300, uint64(q)), Properties: &paho.PublishProperties{
			ContentType: "application/x-thing; charset=utf-8", ResponseTopic: "p5/replies/ü", CorrelationData: []byte{0, 1, 2, 0xff},
			PayloadFormat: u8(0), MessageExpiry: u32(3600),
			User: paho.UserProperties{{Key: "k", Value: "1"}, {Key: "k", Value: "2"}, {Key: "Schlüssel", Value: "Wert 😀"}, {Key: "", Value: ""}},
		}})
		show5("subscriber", s.take(1, quiet))
	}
	s.c.Disconnect(&paho.Disconnect{})
	p.c.Disconnect(&paho.Disconnect{})
}

func requestReply5() {
	server := c5("rr-server", nil)
	server.sub(paho.SubscribeOptions{Topic: "rr/service/+", QoS: 1})
	caller := c5("rr-caller", nil)
	caller.sub(paho.SubscribeOptions{Topic: "rr/inbox/caller", QoS: 1})
	for i := range 3 {
		caller.pub(&paho.Publish{Topic: "rr/service/echo", QoS: 1, Payload: []byte(fmt.Sprintf("ping %d", i)), Properties: &paho.PublishProperties{
			ResponseTopic: "rr/inbox/caller", CorrelationData: []byte(fmt.Sprintf("corr-%d", i))}})
		for _, m := range server.take(1, 0) {
			server.pub(&paho.Publish{Topic: m.Properties.ResponseTopic, QoS: 1, Payload: append([]byte("re: "), m.Payload...), Properties: &paho.PublishProperties{CorrelationData: m.Properties.CorrelationData}})
		}
		show5("caller", caller.take(1, 0))
	}
	say("a request nobody serves:")
	caller.pub(&paho.Publish{Topic: "rr/nobody/here", QoS: 1, Payload: []byte("anyone?")})
	caller.pub(&paho.Publish{Topic: "rr/nobody/here", QoS: 2, Payload: []byte("anyone?")})
	show5("caller", caller.take(0, quiet))
}

func options5() {
	c := c5("opt-a", nil)
	c.sub(paho.SubscribeOptions{Topic: "opt/nolocal", QoS: 1, NoLocal: true}, paho.SubscribeOptions{Topic: "opt/local", QoS: 1})
	c.pub(&paho.Publish{Topic: "opt/nolocal", QoS: 1, Payload: []byte("own, no local")})
	c.pub(&paho.Publish{Topic: "opt/local", QoS: 1, Payload: []byte("own")})
	show5("publisher that subscribes", c.take(1, quiet))

	pub := c5("opt-pub", nil)
	pub.pub(&paho.Publish{Topic: "opt/ret", QoS: 1, Retain: true, Payload: []byte("stored")})
	asPub := c5("opt-rap", nil)
	asPub.sub(paho.SubscribeOptions{Topic: "opt/ret", QoS: 1, RetainAsPublished: true, RetainHandling: 2})
	show5("retain handling 2", asPub.take(0, quiet))
	pub.pub(&paho.Publish{Topic: "opt/ret", QoS: 1, Retain: true, Payload: []byte("live retained")})
	show5("retain as published", asPub.take(1, quiet))
	rh := c5("opt-rh1", nil)
	rh.sub(paho.SubscribeOptions{Topic: "opt/ret", QoS: 1, RetainHandling: 1})
	show5("retain handling 1, new subscription", rh.take(1, quiet))
	rh.sub(paho.SubscribeOptions{Topic: "opt/ret", QoS: 1, RetainHandling: 1})
	show5("retain handling 1, existing subscription", rh.take(0, quiet))
	rh.sub(paho.SubscribeOptions{Topic: "opt/ret", QoS: 1})
	show5("retain handling 0, existing subscription", rh.take(1, quiet))

	ids := c5("opt-ids", nil)
	id := 268435455
	a, err := ids.c.Subscribe(ctx(), &paho.Subscribe{Properties: &paho.SubscribeProperties{SubscriptionIdentifier: &id}, Subscriptions: []paho.SubscribeOptions{{Topic: "opt/id/+", QoS: 1}}})
	say("suback %v %v", a.Reasons, err == nil)
	pub.pub(&paho.Publish{Topic: "opt/id/x", QoS: 1, Payload: []byte("with identifier")})
	show5("subscription identifier", ids.take(1, quiet))
}

func expiry5() {
	keep := func(cp *paho.Connect) {
		cp.CleanStart = false
		cp.Properties = &paho.ConnectProperties{SessionExpiryInterval: u32(600)}
	}
	s := c5("exp-sub", keep)
	s.sub(paho.SubscribeOptions{Topic: "exp/#", QoS: 1})
	s.c.Disconnect(&paho.Disconnect{})
	p := c5("exp-pub", nil)
	p.pub(&paho.Publish{Topic: "exp/short", QoS: 1, Payload: []byte("expires"), Properties: &paho.PublishProperties{MessageExpiry: u32(1)}})
	p.pub(&paho.Publish{Topic: "exp/long", QoS: 1, Payload: []byte("stays"), Properties: &paho.PublishProperties{MessageExpiry: u32(600)}})
	p.pub(&paho.Publish{Topic: "exp/none", QoS: 1, Payload: []byte("no expiry")})
	p.pub(&paho.Publish{Topic: "exp/retained", QoS: 1, Retain: true, Payload: []byte("expiring retained"), Properties: &paho.PublishProperties{MessageExpiry: u32(1)}})
	time.Sleep(4 * time.Second)
	s = c5("exp-sub", keep)
	say("session present %v", s.connack.SessionPresent)
	queued := s.take(2, quiet)
	// the order of messages queued while the client was away is not compared
	sort.Slice(queued, func(i, j int) bool { return queued[i].Topic < queued[j].Topic })
	for _, m := range queued {
		if m.Properties != nil && m.Properties.MessageExpiry != nil {
			e := *m.Properties.MessageExpiry
			say("  %q: remaining expiry below the original: %v", m.Topic, e < 600 && e > 590)
			m.Properties.MessageExpiry = nil
		}
		say("  %s", line5(m))
	}
	late := c5("exp-late", nil)
	late.sub(paho.SubscribeOptions{Topic: "exp/retained", QoS: 1})
	show5("late subscriber", late.take(0, quiet))
	p.pub(&paho.Publish{Topic: "exp/retained", QoS: 1, Retain: true, Payload: []byte{}})
}

func session5() {
	with := func(expiry uint32, clean bool) func(*paho.Connect) {
		return func(cp *paho.Connect) {
			cp.CleanStart = clean
			cp.Properties = &paho.ConnectProperties{SessionExpiryInterval: u32(expiry)}
		}
	}
	a := c5("s5", with(600, true))
	say("first: present %v", a.connack.SessionPresent)
	a.sub(paho.SubscribeOptions{Topic: "s5/t", QoS: 2})
	a.c.Disconnect(&paho.Disconnect{})
	p := c5("s5-pub", nil)
	p.pub(&paho.Publish{Topic: "s5/t", QoS: 2, Payload: []byte("while away")})
	b := c5("s5", with(1, false))
	say("second: present %v", b.connack.SessionPresent)
	show5("resumed", b.take(1, quiet))
	b.c.Disconnect(&paho.Disconnect{})
	time.Sleep(3 * time.Second)
	p.pub(&paho.Publish{Topic: "s5/t", QoS: 1, Payload: []byte("after the expiry")})
	c := c5("s5", with(600, false))
	say("third, after the expiry: present %v", c.connack.SessionPresent)
	show5("expired", c.take(0, quiet))
	c.c.Disconnect(&paho.Disconnect{Properties: &paho.DisconnectProperties{SessionExpiryInterval: u32(0)}, ReasonCode: 0})
	time.Sleep(200 * time.Millisecond)
	d := c5("s5", with(600, false))
	say("fourth, expiry set to 0 at disconnect: present %v", d.connack.SessionPresent)

	auto := c5("", nil)
	say("empty client id: connected %v, assigned id given %v", auto.connack.ReasonCode == 0,
		auto.connack.Properties != nil && auto.connack.Properties.AssignedClientID != "")
}

func shared5() {
	var workers []*client5
	for i := range 3 {
		w := c5(fmt.Sprintf("s5w%d", i), nil)
		w.sub(paho.SubscribeOptions{Topic: "$share/w5/tasks/#", QoS: 2})
		workers = append(workers, w)
	}
	p := c5("s5-shared-pub", nil)
	const n = 90
	for i := range n {
		_, err := p.c.Publish(ctx(), &paho.Publish{Topic: fmt.Sprintf("tasks/%d", i%4), QoS: byte(1 + i%2), Payload: []byte(fmt.Sprintf("task %d", i))})
		sayErrIf("publish", err)
	}
	time.Sleep(time.Second)
	var all []string
	for _, w := range workers {
		for len(w.inbox) > 0 {
			all = append(all, string((<-w.inbox).Payload))
		}
	}
	sort.Strings(all)
	uniq := map[string]bool{}
	for _, a := range all {
		uniq[a] = true
	}
	say("%d publishes, %d deliveries, %d different: %s", n, len(all), len(uniq), payloadText([]byte(strings.Join(all, ","))))
}

func auth5() {
	try := func(what, user, pass string) {
		cl, err := connect5("a5", func(cp *paho.Connect) {
			if user != "" {
				cp.Username, cp.UsernameFlag = user, true
				cp.Password, cp.PasswordFlag = []byte(pass), true
			}
		})
		if cl == nil || cl.connack == nil {
			say("%s: no CONNACK", what)
			return
		}
		say("%s: reason 0x%02x error %v", what, cl.connack.ReasonCode, err != nil)
		if err == nil {
			cl.c.Disconnect(&paho.Disconnect{})
			time.Sleep(100 * time.Millisecond)
		}
	}
	try("right password", "alice", "secret")
	try("wrong password", "alice", "wrong")
	try("unknown user", "mallory", "secret")
	try("no user name", "", "")
}
