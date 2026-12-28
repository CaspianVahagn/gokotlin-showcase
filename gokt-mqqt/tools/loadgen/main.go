// loadgen drives one MQTT broker with paho.mqtt.golang clients for a fixed time and prints one result line:
// messages per second, latency percentiles (publish to delivery) and errors. The same binary measures mochi-ref and gokt-mqqt.
//
//	go run ./tools/loadgen -addr localhost:11883 -scenario pubsub -qos 1 -size 256 -duration 5s
//
// Scenarios:
//
//	pub        -pubs publishers, nobody subscribed (ingest only)
//	pubsub     -pubs publishers, each with its own subscriber (1:1 per pair)
//	fanout     1 publisher, -subs subscribers on the same topic (1:N)
//	fanin      -pubs publishers, 1 subscriber on a wildcard (N:1)
//	shared     1 publisher, -subs workers in one $share group
//	retained   -pubs publishers set retained messages on distinct topics, then -subs clients subscribe to "#" and receive them all
//	idle       -conns raw TCP clients connect (CONNECT/CONNACK) and stay idle: connect rate; the script reads the broker's RSS
//	persistent -phase publish: a clean=false QoS 1 subscriber subscribes and leaves, the publisher sends -count messages;
//	           -phase drain: the subscriber comes back and receives them (scripts/bench.sh restarts the broker in between)
package main

import (
	"encoding/binary"
	"flag"
	"fmt"
	"net"
	"os"
	"slices"
	"sync"
	"sync/atomic"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
)

var (
	addr     = flag.String("addr", "localhost:1883", "broker address")
	scenario = flag.String("scenario", "pubsub", "pub | pubsub | fanout | fanin | shared | retained | idle | persistent")
	qos      = flag.Int("qos", 0, "QoS of publish and subscribe")
	size     = flag.Int("size", 256, "payload bytes (at least 8: the send time)")
	duration = flag.Duration("duration", 5*time.Second, "how long to publish")
	pubs     = flag.Int("pubs", 1, "publishers")
	subs     = flag.Int("subs", 1, "subscribers")
	conns    = flag.Int("conns", 10000, "idle connections")
	count    = flag.Int("count", 10000, "messages of the persistent and retained scenarios")
	phase    = flag.String("phase", "publish", "persistent: publish | drain")
	window   = flag.Int("window", 64, "unacknowledged QoS 1/2 publishes per publisher")
)

type stats struct {
	sent, received, errors atomic.Int64
	mu                     sync.Mutex
	lat                    []time.Duration
}

func (s *stats) record(payload []byte) {
	s.received.Add(1)
	if len(payload) < 8 {
		return
	}
	d := time.Duration(time.Now().UnixNano() - int64(binary.BigEndian.Uint64(payload)))
	s.mu.Lock()
	if len(s.lat) < 2_000_000 {
		s.lat = append(s.lat, d)
	}
	s.mu.Unlock()
}

func (s *stats) percentile(p float64) time.Duration {
	if len(s.lat) == 0 {
		return 0
	}
	return s.lat[int(float64(len(s.lat)-1)*p)]
}

func client(id string, clean bool) mqtt.Client {
	o := mqtt.NewClientOptions().AddBroker("tcp://" + *addr).SetClientID(id).SetCleanSession(clean).
		SetAutoReconnect(false).SetOrderMatters(false).SetKeepAlive(60 * time.Second).SetWriteTimeout(10 * time.Second).
		SetMessageChannelDepth(10000)
	c := mqtt.NewClient(o)
	if t := c.Connect(); !t.WaitTimeout(10*time.Second) || t.Error() != nil {
		fmt.Fprintf(os.Stderr, "connect %s: %v\n", id, t.Error())
		os.Exit(1)
	}
	return c
}

func subscribe(c mqtt.Client, filter string, s *stats) {
	t := c.Subscribe(filter, byte(*qos), func(_ mqtt.Client, m mqtt.Message) { s.record(m.Payload()) })
	if !t.WaitTimeout(10*time.Second) || t.Error() != nil {
		fmt.Fprintf(os.Stderr, "subscribe %s: %v\n", filter, t.Error())
		os.Exit(1)
	}
}

// publishFor publishes to topic until the deadline, keeping at most -window QoS 1/2 tokens open.
func publishFor(c mqtt.Client, topic string, deadline time.Time, s *stats) {
	payload := make([]byte, max(*size, 8))
	var open []mqtt.Token
	for time.Now().Before(deadline) {
		binary.BigEndian.PutUint64(payload, uint64(time.Now().UnixNano()))
		t := c.Publish(topic, byte(*qos), false, slices.Clone(payload))
		s.sent.Add(1)
		if *qos == 0 {
			continue
		}
		open = append(open, t)
		if len(open) >= *window {
			for _, t := range open {
				if !t.WaitTimeout(10*time.Second) || t.Error() != nil {
					s.errors.Add(1)
				}
			}
			open = open[:0]
		}
	}
	for _, t := range open {
		if !t.WaitTimeout(10*time.Second) || t.Error() != nil {
			s.errors.Add(1)
		}
	}
}

// drain waits until received reaches want or nothing arrives for 2 s.
func drain(s *stats, want int64) {
	last, idle := s.received.Load(), time.Now()
	for s.received.Load() < want && time.Since(idle) < 2*time.Second {
		time.Sleep(10 * time.Millisecond)
		if n := s.received.Load(); n != last {
			last, idle = n, time.Now()
		}
	}
}

func main() {
	flag.Parse()
	s := &stats{}
	var elapsed time.Duration
	run := func(publishers []mqtt.Client, topic func(i int) string, expectPerMessage int) {
		start := time.Now()
		deadline := start.Add(*duration)
		var wg sync.WaitGroup
		for i, c := range publishers {
			wg.Go(func() { publishFor(c, topic(i), deadline, s) })
		}
		wg.Wait()
		drain(s, s.sent.Load()*int64(expectPerMessage))
		elapsed = time.Since(start)
	}
	all := []mqtt.Client{}
	newClient := func(id string, clean bool) mqtt.Client { c := client(id, clean); all = append(all, c); return c }

	switch *scenario {
	case "pub":
		var ps []mqtt.Client
		for i := range *pubs {
			ps = append(ps, newClient(fmt.Sprintf("lg-pub-%d", i), true))
		}
		run(ps, func(i int) string { return fmt.Sprintf("lg/pub/%d", i) }, 0)
	case "pubsub":
		var ps []mqtt.Client
		for i := range *pubs {
			subscribe(newClient(fmt.Sprintf("lg-sub-%d", i), true), fmt.Sprintf("lg/pair/%d", i), s)
			ps = append(ps, newClient(fmt.Sprintf("lg-pub-%d", i), true))
		}
		run(ps, func(i int) string { return fmt.Sprintf("lg/pair/%d", i) }, 1)
	case "fanout":
		for i := range *subs {
			subscribe(newClient(fmt.Sprintf("lg-sub-%d", i), true), "lg/fan", s)
		}
		run([]mqtt.Client{newClient("lg-pub", true)}, func(int) string { return "lg/fan" }, *subs)
	case "fanin":
		subscribe(newClient("lg-sub", true), "lg/in/+", s)
		var ps []mqtt.Client
		for i := range *pubs {
			ps = append(ps, newClient(fmt.Sprintf("lg-pub-%d", i), true))
		}
		run(ps, func(i int) string { return fmt.Sprintf("lg/in/%d", i) }, 1)
	case "shared":
		for i := range *subs {
			subscribe(newClient(fmt.Sprintf("lg-worker-%d", i), true), "$share/lg/lg/jobs", s)
		}
		run([]mqtt.Client{newClient("lg-pub", true)}, func(int) string { return "lg/jobs" }, 1)
	case "retained":
		p := newClient("lg-pub", true)
		payload := make([]byte, max(*size, 8))
		for i := range *count {
			p.Publish(fmt.Sprintf("lg/ret/%d", i), 1, true, payload).WaitTimeout(10 * time.Second)
		}
		start := time.Now()
		for i := range *subs {
			subscribe(newClient(fmt.Sprintf("lg-sub-%d", i), true), "lg/ret/#", s)
		}
		drain(s, int64(*count**subs))
		elapsed = time.Since(start)
		s.sent.Store(int64(*count * *subs))
	case "idle":
		start := time.Now()
		var open []net.Conn
		for i := range *conns {
			c, err := connectRaw(fmt.Sprintf("lg-idle-%d", i))
			if err != nil {
				s.errors.Add(1)
				continue
			}
			open = append(open, c)
		}
		elapsed = time.Since(start)
		s.sent.Store(int64(len(open)))
		fmt.Printf("scenario=idle conns=%d connect/s=%.0f errors=%d\n", len(open), float64(len(open))/elapsed.Seconds(), s.errors.Load())
		time.Sleep(time.Second) // the broker's peak RSS (VmHWM, read by scripts/bench.sh afterwards) includes the idle connections
		for _, c := range open {
			c.Close()
		}
		return
	case "persistent":
		*qos = 1
		if *phase == "publish" {
			sub := client("lg-persistent", false)
			subscribe(sub, "lg/persist", s)
			sub.Disconnect(100)
			p := newClient("lg-pub", true)
			start := time.Now()
			payload := make([]byte, max(*size, 8))
			for range *count {
				binary.BigEndian.PutUint64(payload, uint64(time.Now().UnixNano()))
				if t := p.Publish("lg/persist", 1, false, slices.Clone(payload)); !t.WaitTimeout(10*time.Second) || t.Error() != nil {
					s.errors.Add(1)
				}
				s.sent.Add(1)
			}
			elapsed = time.Since(start)
			fmt.Printf("scenario=persistent phase=publish sent=%d msgs/s=%.0f errors=%d\n", s.sent.Load(), float64(s.sent.Load())/elapsed.Seconds(), s.errors.Load())
			p.Disconnect(100)
			return
		}
		start := time.Now()
		o := mqtt.NewClientOptions().AddBroker("tcp://" + *addr).SetClientID("lg-persistent").SetCleanSession(false).
			SetAutoReconnect(false).SetOrderMatters(false).SetMessageChannelDepth(10000).
			SetDefaultPublishHandler(func(_ mqtt.Client, m mqtt.Message) { s.record(m.Payload()) })
		sub := mqtt.NewClient(o)
		sub.Connect().WaitTimeout(10 * time.Second)
		drain(s, int64(*count))
		elapsed = time.Since(start)
		fmt.Printf("scenario=persistent phase=drain received=%d/%d msgs/s=%.0f\n", s.received.Load(), *count, float64(s.received.Load())/elapsed.Seconds())
		sub.Disconnect(100)
		return
	default:
		fmt.Fprintf(os.Stderr, "unknown scenario %q\n", *scenario)
		os.Exit(2)
	}
	for _, c := range all {
		c.Disconnect(50)
	}
	slices.Sort(s.lat)
	rate := float64(s.received.Load()) / elapsed.Seconds()
	if *scenario == "pub" {
		rate = float64(s.sent.Load()) / elapsed.Seconds()
	}
	p50, p99 := s.percentile(0.50).Round(time.Microsecond).String(), s.percentile(0.99).Round(time.Microsecond).String()
	if *scenario == "retained" { // the retained payload carries no send time
		p50, p99 = "-", "-"
	}
	fmt.Printf("scenario=%s qos=%d size=%d pubs=%d subs=%d sent=%d received=%d msgs/s=%.0f p50=%s p99=%s errors=%d\n",
		*scenario, *qos, *size, *pubs, *subs, s.sent.Load(), s.received.Load(), rate, p50, p99, s.errors.Load())
}

// connectRaw opens a TCP connection and completes CONNECT / CONNACK (3.1.1, clean, keep-alive 0) without a paho client.
func connectRaw(id string) (net.Conn, error) {
	c, err := net.Dial("tcp", *addr)
	if err != nil {
		return nil, err
	}
	body := append([]byte{0, 4, 'M', 'Q', 'T', 'T', 4, 2, 0, 0, byte(len(id) >> 8), byte(len(id))}, id...)
	if _, err := c.Write(append([]byte{0x10, byte(len(body))}, body...)); err != nil {
		c.Close()
		return nil, err
	}
	ack := make([]byte, 4)
	c.SetReadDeadline(time.Now().Add(10 * time.Second))
	if _, err := c.Read(ack); err != nil || ack[0] != 0x20 || ack[3] != 0 {
		c.Close()
		return nil, fmt.Errorf("connack %x %v", ack, err)
	}
	c.SetReadDeadline(time.Time{})
	return c, nil
}
