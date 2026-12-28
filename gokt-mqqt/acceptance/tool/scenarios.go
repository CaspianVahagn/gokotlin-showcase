package main

import (
	"fmt"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

const quiet = 500 * time.Millisecond

func init() {
	register("payload-sizes", payloadSizes)
	register("unicode-topics", unicodeTopics)
	register("wildcard-matrix", wildcardMatrix)
	register("qos-downgrade", qosDowngrade)
	register("publisher-order", publisherOrder)
	register("session-resume", sessionResume)
	register("session-clean-discards", sessionClean)
	register("offline-queue", offlineQueue)
	register("retained-lifecycle", retainedLifecycle)
	register("retained-many", retainedMany)
	register("wills", wills)
	register("shared-groups", sharedGroups)
	register("overlapping-subscriptions", overlapping)
	register("unsubscribe", unsubscribeStops)
	register("many-clients", manyClients)
	register("takeover-client", takeoverClient)
	register("request-reply-v311", requestReply311)
	registerAuth("auth-client", authClient)
}

func payloadSizes() {
	sub := connect("size-sub")
	sub.sub("size/#", 2)
	pub := connect("size-pub")
	// 262000 is just below the largest packet of 256 KiB
	for _, n := range []int{0, 1, 127, 128, 16383, 16384, 65535, 65536, 200000, 262000} {
		for q := byte(0); q <= 2; q++ {
			pub.pub(fmt.Sprintf("size/%d/%d", n, q), q, false, blob(n, uint64(n*3+int(q))))
			ms := sub.take(1, 50*time.Millisecond)
			want := payloadText(blob(n, uint64(n*3+int(q))))
			ok := len(ms) == 1 && payloadText(ms[0].Payload()) == want
			say("size %d qos %d: delivered %d, intact %v", n, q, len(ms), ok)
			if ok {
				say("  %s", line(ms[0]))
			}
		}
	}
	sub.bye()
	pub.bye()
}

func unicodeTopics() {
	sub := connect("uni-sub")
	for _, f := range []string{"räume/küche/+", "日本/#", "emoji/😀", "with space/a b", "a//b", "/lead", "trail/", "Case/Sensitive", "nfc/é"} {
		say("subscribe %q: %d", f, sub.sub(f, 1))
	}
	pub := connect("uni-pub")
	topics := []string{"räume/küche/°C", "räume/bad/x", "日本/東京", "日本", "emoji/😀", "emoji/😁", "with space/a b", "a//b", "a/b",
		"/lead", "lead", "trail/", "trail", "Case/Sensitive", "case/sensitive", "nfc/é", "nfc/e\u0301", strings.Repeat("x", 4000)}
	for _, t := range topics {
		pub.pub(t, 1, false, []byte("payload of "+strconv.Itoa(len(t))))
	}
	show("subscriber", sub.take(9, quiet))
	long := "long/" + strings.Repeat("é", 30000)
	sub.sub(long, 1)
	pub.pub(long, 1, false, []byte("long topic"))
	ms := sub.take(1, quiet)
	say("topic of %d bytes: delivered %d, same %v", len(long), len(ms), len(ms) == 1 && ms[0].Topic() == long)
	sub.bye()
	pub.bye()
}

// wildcardMatrix subscribes one client per filter of wildcards.txt and publishes every topic of it.
func wildcardMatrix() {
	var filters, topics []string
	for _, l := range dataLines("wildcards.txt") {
		kind, v, _ := strings.Cut(l, " ")
		if kind == "filter" {
			filters = append(filters, v)
		} else {
			topics = append(topics, v)
		}
	}
	subs := make([]*client, len(filters))
	for i, f := range filters {
		subs[i] = connect("wm-" + strconv.Itoa(i))
		if got := subs[i].sub(f, 0); got != 0 {
			say("filter %q refused: %d", f, got)
		}
	}
	pub := connect("wm-pub")
	for _, t := range topics {
		pub.pub(t, 1, false, []byte(t))
	}
	time.Sleep(time.Second)
	for i, f := range filters {
		var got []string
		for len(subs[i].inbox) > 0 {
			got = append(got, strconv.Quote((<-subs[i].inbox).Topic()))
		}
		sort.Strings(got)
		say("%q matches %d: %s", f, len(got), strings.Join(got, " "))
		subs[i].bye()
	}
	pub.bye()
}

func qosDowngrade() {
	var subs []*client
	for q := byte(0); q <= 2; q++ {
		c := connect(fmt.Sprintf("down-sub%d", q))
		say("granted %d", c.sub("down/t", q))
		subs = append(subs, c)
	}
	pub := connect("down-pub")
	for q := byte(0); q <= 2; q++ {
		pub.pub("down/t", q, false, []byte(fmt.Sprintf("published at %d", q)))
	}
	for q, c := range subs {
		show(fmt.Sprintf("subscriber of qos %d", q), c.take(3, quiet))
		c.bye()
	}
	pub.bye()
}

func publisherOrder() {
	const pubs, n = 5, 150
	for q := byte(0); q <= 2; q++ {
		sub := connect(fmt.Sprintf("order-sub%d", q))
		sub.sub("order/+", q)
		var wg sync.WaitGroup
		for p := range pubs {
			c := connect(fmt.Sprintf("order-pub%d-%d", q, p))
			wg.Add(1)
			go func() {
				defer wg.Done()
				for i := range n {
					c.pub(fmt.Sprintf("order/%d", p), q, false, []byte(strconv.Itoa(i)))
				}
				c.bye()
			}()
		}
		wg.Wait()
		ms := sub.take(pubs*n, quiet)
		next := map[string]int{}
		inOrder := true
		for _, m := range ms {
			i, _ := strconv.Atoi(string(m.Payload()))
			if i != next[m.Topic()] {
				inOrder = false
			}
			next[m.Topic()] = i + 1
		}
		say("qos %d: received %d of %d, order per publisher kept: %v", q, len(ms), pubs*n, inOrder)
		sub.bye()
	}
}

func sessionResume() {
	sub, present, err := tryConnect("resume-sub", opt{keep: true})
	say("first connect: present=%v err=%v", present, err != nil)
	sub.sub("resume/q2", 2)
	sub.sub("resume/q1", 1)
	sub.sub("resume/q0", 0)
	sub.bye()
	time.Sleep(100 * time.Millisecond)
	pub := connect("resume-pub")
	for i := range 5 {
		for q := byte(0); q <= 2; q++ {
			pub.pub(fmt.Sprintf("resume/q%d", q), q, false, []byte(fmt.Sprintf("offline %d at %d", i, q)))
		}
	}
	again, present, err := tryConnect("resume-sub", opt{keep: true})
	say("second connect: present=%v err=%v", present, err != nil)
	// QoS 0 is not asserted here: a broker may or may not keep it for an offline client
	// The order between the queued messages and the DUP flag are not compared here (raw-persistent-resume has the flag)
	var ms []string
	for _, m := range again.take(10, quiet) {
		if m.Qos() > 0 {
			ms = append(ms, strings.TrimSuffix(line(m), " dup"))
		}
	}
	sort.Strings(ms)
	say("queued qos 1/2 messages: %d (as a set):", len(ms))
	for _, m := range ms {
		say("  %s", m)
	}
	pub.pub("resume/q1", 1, false, []byte("live again"))
	show("after resume", again.take(1, quiet))
	again.kill()
	time.Sleep(200 * time.Millisecond)
	pub.pub("resume/q2", 2, false, []byte("after a broken connection"))
	third, present, _ := tryConnect("resume-sub", opt{keep: true})
	say("third connect: present=%v", present)
	var last []string
	for _, m := range third.take(1, quiet) {
		last = append(last, strings.TrimSuffix(line(m), " dup"))
	}
	say("third received %v", last)
	third.bye()
	pub.bye()
}

func sessionClean() {
	sub, _, _ := tryConnect("clean-sub", opt{keep: true})
	sub.sub("clean/t", 1)
	sub.bye()
	pub := connect("clean-pub")
	pub.pub("clean/t", 1, false, []byte("queued then discarded"))
	c, present, _ := tryConnect("clean-sub", opt{})
	say("clean connect: present=%v", present)
	show("clean client", c.take(0, quiet))
	pub.pub("clean/t", 1, false, []byte("no subscription left"))
	show("clean client", c.take(0, quiet))
	c.bye()
	back, present, _ := tryConnect("clean-sub", opt{keep: true})
	say("keep connect after clean: present=%v", present)
	show("returning client", back.take(0, quiet))
	back.bye()
	pub.bye()
}

func offlineQueue() {
	sub, _, _ := tryConnect("queue-sub", opt{keep: true})
	sub.sub("queue/t", 1)
	sub.bye()
	pub := connect("queue-pub")
	for i := range 600 {
		pub.pub("queue/t", 1, false, []byte(strconv.Itoa(i)))
	}
	back, _, _ := tryConnect("queue-sub", opt{keep: true})
	ms := back.take(600, quiet)
	// The order is not compared: the original does not keep it for messages queued while the client was away
	seen := map[string]bool{}
	for _, m := range ms {
		seen[string(m.Payload())] = true
	}
	say("queued 600, received %d, different %d", len(ms), len(seen))
	back.bye()
	pub.bye()
}

func retainedLifecycle() {
	pub := connect("ret-pub")
	look := func(step string) {
		c := connect("ret-look-" + step)
		c.sub("ret/#", 2)
		showSet("new subscriber after "+step, c.take(0, quiet))
		c.bye()
	}
	live := connect("ret-live")
	live.sub("ret/#", 2)
	pub.pub("ret/a", 0, true, []byte("first a, qos 0"))
	pub.pub("ret/b", 1, true, []byte("first b, qos 1"))
	pub.pub("ret/c/d", 2, true, blob(5000, 1))
	showSet("subscriber that was there before", live.take(3, quiet))
	look("set")
	pub.pub("ret/a", 1, true, []byte("second a"))
	pub.pub("ret/b", 1, false, []byte("not retained, b stays"))
	showSet("subscriber that was there before", live.take(2, quiet))
	look("replace")
	pub.pub("ret/a", 0, true, nil)
	pub.pub("ret/c/d", 1, true, []byte{})
	showSet("subscriber that was there before", live.take(2, quiet))
	look("clear")
	low := connect("ret-low")
	low.sub("ret/b", 0)
	show("subscriber at qos 0", low.take(1, quiet))
	low.sub("ret/b", 1)
	show("same subscription again", low.take(1, quiet))
	pub.pub("ret/b", 1, true, nil)
	look("clear all")
	low.bye()
	live.bye()
	pub.bye()
}

func retainedMany() {
	pub := connect("many-ret-pub")
	for i := range 500 {
		pub.pub(fmt.Sprintf("many/%d/%d", i%10, i), 1, true, []byte(strconv.Itoa(i*i)))
	}
	for _, f := range []string{"many/#", "many/3/+", "+/7/+", "many/+", "many/1/11"} {
		c := connect("many-ret-" + strconv.Itoa(len(f)) + "-" + strings.NewReplacer("/", "_", "#", "h", "+", "p").Replace(f))
		c.sub(f, 0)
		var l []string
		for _, m := range c.take(0, quiet) {
			l = append(l, m.Topic()+"="+string(m.Payload())+" r="+strconv.FormatBool(m.Retained()))
		}
		sort.Strings(l)
		say("%q: %d retained, %s", f, len(l), payloadText([]byte(strings.Join(l, ";"))))
		c.bye()
	}
	pub.bye()
}

func wills() {
	watch := connect("will-watch")
	watch.sub("will/#", 2)
	for q := byte(0); q <= 2; q++ {
		c := connectWith(fmt.Sprintf("dies%d", q), opt{will: &willSpec{topic: fmt.Sprintf("will/q%d", q), payload: "gone", qos: q}})
		c.kill()
		show("watcher after a broken connection", watch.take(1, quiet))
	}
	c := connectWith("leaves", opt{will: &willSpec{topic: "will/no", payload: "never", qos: 1}})
	c.bye()
	show("watcher after DISCONNECT", watch.take(0, quiet))
	r := connectWith("dies-retained", opt{will: &willSpec{topic: "will/status", payload: "offline", qos: 1, retain: true}})
	r.pub("will/status", 1, true, []byte("online"))
	show("watcher", watch.take(1, quiet))
	r.kill()
	show("watcher", watch.take(1, quiet))
	late := connect("will-late")
	late.sub("will/status", 1)
	show("late subscriber", late.take(1, quiet))
	late.pub("will/status", 1, true, nil)
	show("watcher", watch.take(1, quiet))
	late.bye()
	watch.bye()
}

func sharedGroups() {
	worker := func(id, filter string) *client {
		c := connect(id)
		say("%s subscribe %q: %d", id, filter, c.sub(filter, 1))
		return c
	}
	var red, blue []*client
	for i := range 4 {
		red = append(red, worker(fmt.Sprintf("red%d", i), "$share/red/jobs/+"))
	}
	for i := range 2 {
		blue = append(blue, worker(fmt.Sprintf("blue%d", i), "$share/blue/jobs/#"))
	}
	plain := worker("plain", "jobs/+")
	pub := connect("job-pub")
	round := func(from, to int, members map[string][]*client) {
		for i := from; i < to; i++ {
			pub.pub("jobs/"+strconv.Itoa(i%3), 1, false, []byte(strconv.Itoa(i)))
		}
		for _, name := range []string{"red", "blue", "plain"} {
			seen := map[string]int{}
			total := 0
			want := to - from
			deadline := time.Now().Add(5 * time.Second)
			idle := time.Now()
			for time.Now().Before(deadline) {
				got := false
				for _, c := range members[name] {
					select {
					case m := <-c.inbox:
						seen[string(m.Payload())]++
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
				time.Sleep(10 * time.Millisecond)
			}
			once := len(seen) == want
			for _, n := range seen {
				once = once && n == 1
			}
			say("group %s: %d messages for %d publishes, each exactly once: %v", name, total, want, once)
		}
	}
	round(0, 400, map[string][]*client{"red": red, "blue": blue, "plain": {plain}})
	red[0].unsub("$share/red/jobs/+")
	red[1].bye()
	blue[0].kill()
	time.Sleep(300 * time.Millisecond)
	round(400, 600, map[string][]*client{"red": red[2:], "blue": blue[1:], "plain": {plain}})
	say("left member got %d, unsubscribed member got %d", len(red[1].inbox), len(red[0].inbox))
	// a retained message is not sent to a shared subscription
	pub.pub("jobs/r", 1, true, []byte("retained job"))
	plain.take(1, quiet)
	for _, c := range append(red[2:], blue[1:]...) {
		c.take(0, 100*time.Millisecond)
	}
	n := worker("red-new", "$share/fresh/jobs/r")
	show("new shared subscriber", n.take(0, quiet))
	pub.pub("jobs/r", 1, true, nil)
	pub.bye()
}

func overlapping() {
	c := connect("overlap")
	c.sub("o/#", 0)
	c.sub("o/+", 1)
	c.sub("o/x", 2)
	pub := connect("overlap-pub")
	pub.pub("o/x", 2, false, []byte("three filters"))
	show("client with three matching filters", c.take(1, quiet))
	c.unsub("o/x")
	pub.pub("o/x", 2, false, []byte("two filters"))
	show("after unsubscribe of the exact one", c.take(1, quiet))
	// the same filter again replaces the subscription
	c.sub("o/+", 0)
	c.unsub("o/#")
	pub.pub("o/x", 2, false, []byte("one filter at qos 0"))
	show("after resubscribe at qos 0", c.take(1, quiet))
	c.bye()
	pub.bye()
}

func unsubscribeStops() {
	c := connect("unsub")
	c.sub("u/a", 1)
	c.sub("u/b", 1)
	pub := connect("unsub-pub")
	c.unsub("u/a")
	c.unsub("u/never-subscribed")
	pub.pub("u/a", 1, false, []byte("a"))
	pub.pub("u/b", 1, false, []byte("b"))
	show("subscriber", c.take(1, quiet))
	c.bye()
	pub.bye()
}

func manyClients() {
	const n = 200
	cs := make([]*client, n)
	var wg sync.WaitGroup
	for i := range n {
		wg.Add(1)
		go func() {
			defer wg.Done()
			cs[i] = connect(fmt.Sprintf("crowd%d", i))
			cs[i].sub(fmt.Sprintf("crowd/%d", i), 1)
			cs[i].sub("crowd/all", 1)
		}()
	}
	wg.Wait()
	for i := range n {
		wg.Add(1)
		go func() {
			defer wg.Done()
			cs[i].pub(fmt.Sprintf("crowd/%d", (i+1)%n), 1, false, []byte(fmt.Sprintf("from %d", i)))
		}()
	}
	wg.Wait()
	pub := connect("crowd-pub")
	pub.pub("crowd/all", 1, false, []byte("to all"))
	right := 0
	for i, c := range cs {
		var got []string
		for _, m := range c.take(2, 100*time.Millisecond) {
			got = append(got, m.Topic()+":"+string(m.Payload()))
		}
		sort.Strings(got)
		want := []string{fmt.Sprintf("crowd/%d:from %d", i, (i+n-1)%n), "crowd/all:to all"}
		sort.Strings(want)
		if strings.Join(got, "|") == strings.Join(want, "|") {
			right++
		}
		c.bye()
	}
	say("%d of %d clients got exactly their two messages", right, n)
	pub.bye()
}

func takeoverClient() {
	a, _, _ := tryConnect("twin", opt{keep: true, will: &willSpec{topic: "twin/will", payload: "first twin", qos: 1}})
	a.sub("twin/t", 1)
	watch := connect("twin-watch")
	watch.sub("twin/will", 1)
	b, present, _ := tryConnect("twin", opt{keep: true})
	say("second client with the same id: present=%v", present)
	time.Sleep(300 * time.Millisecond)
	say("first connection open: %v", a.c.IsConnectionOpen())
	show("watcher", watch.take(1, quiet))
	watch.pub("twin/t", 1, false, []byte("who gets it"))
	show("second client", b.take(1, quiet))
	show("first client", a.take(0, quiet))
	b.bye()
	watch.bye()
}

func requestReply311() {
	var servers []*client
	for i := range 3 {
		s := connect(fmt.Sprintf("server%d", i))
		s.sub("$share/srv/req/+", 1)
		servers = append(servers, s)
	}
	var wg sync.WaitGroup
	for _, s := range servers {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				select {
				case m := <-s.inbox:
					s.pub("res/"+strings.TrimPrefix(m.Topic(), "req/"), 1, false, []byte("re: "+string(m.Payload())))
				case <-time.After(2 * time.Second):
					return
				}
			}
		}()
	}
	c := connect("caller")
	c.sub("res/caller", 1)
	right := 0
	for i := range 60 {
		c.pub("req/caller", 1, false, []byte(strconv.Itoa(i)))
		ms := c.take(1, 0)
		if len(ms) == 1 && string(ms[0].Payload()) == "re: "+strconv.Itoa(i) {
			right++
		}
	}
	say("%d of 60 requests answered by the right reply", right)
	wg.Wait()
	show("caller", c.take(0, quiet))
	c.bye()
}

func authClient() {
	try := func(what, user, pass string) {
		cl, _, err := tryConnect("auth-"+strconv.Itoa(len(what)), opt{user: user, pass: pass})
		if err != nil {
			say("%s: refused, %v", what, err)
			return
		}
		say("%s: allowed", what)
		cl.sub("auth/t", 1)
		cl.pub("auth/t", 1, false, []byte("as "+user))
		show("  own message", cl.take(1, quiet))
		cl.bye()
	}
	try("right password", "alice", "secret")
	try("wrong password", "alice", "Secret")
	try("password with a suffix", "alice", "secretx")
	try("password prefix", "alice", "secre")
	try("empty password", "alice", "")
	try("unknown user", "bob", "secret")
	try("user in another case", "Alice", "secret")
	try("no user name", "", "")
}
