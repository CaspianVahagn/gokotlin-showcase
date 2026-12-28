// Command loadgen measures one scenario against a NATS server with the official Go client and prints one result line
// (scripts/bench.sh parses it). It is Go, not Kotlin: it is the measuring instrument, the same for both servers.
//
// Scenarios: pub (publish only), pubsub (1 publisher : 1 subscriber), fanout (1 : -subs subscribers), queue (1 : -workers in one
// queue group), reqrep (request/reply, latency percentiles), stream (nats-gokt only: publish -msgs to a stream with a PubAck each,
// pipelined, then pull them in batches and acknowledge each).
//
// Output: scenario=<s> size=<b> msgs=<n> secs=<t> rate=<msgs/s> [p50_us= p99_us= p999_us=] [consume_rate=]
package main

import (
	"flag"
	"fmt"
	"os"
	"sort"
	"sync"
	"sync/atomic"
	"time"

	"github.com/nats-io/nats.go"
)

func main() {
	url := flag.String("url", "nats://127.0.0.1:14222", "server URL")
	scenario := flag.String("scenario", "pubsub", "pub, pubsub, fanout, queue, reqrep, stream")
	msgs := flag.Int("msgs", 1_000_000, "messages (requests for reqrep)")
	size := flag.Int("size", 128, "payload bytes")
	subs := flag.Int("subs", 10, "subscribers for fanout")
	workers := flag.Int("workers", 5, "queue group members for queue")
	flag.Parse()
	payload := make([]byte, *size)
	var err error
	switch *scenario {
	case "pub":
		err = pubsub(*url, *msgs, payload, 0, false)
	case "pubsub":
		err = pubsub(*url, *msgs, payload, 1, false)
	case "fanout":
		err = pubsub(*url, *msgs, payload, *subs, false)
	case "queue":
		err = pubsub(*url, *msgs, payload, *workers, true)
	case "reqrep":
		err = reqrep(*url, *msgs, payload)
	case "stream":
		err = stream(*url, *msgs, payload)
	default:
		err = fmt.Errorf("unknown scenario %q", *scenario)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "loadgen:", err)
		os.Exit(1)
	}
}

func dial(url string, opts ...nats.Option) (*nats.Conn, error) {
	return nats.Connect(url, append([]nats.Option{nats.MaxReconnects(0), nats.ReconnectBufSize(-1)}, opts...)...)
}

// pubsub publishes n messages and waits until the receivers got them all (each subscriber all of them, or the queue group n in
// total). The rate counts published messages per second, from the first publish to the last delivery.
func pubsub(url string, n int, payload []byte, receivers int, queue bool) error {
	var got atomic.Int64
	want := int64(n) * int64(receivers)
	if queue {
		want = int64(n)
	}
	done := make(chan struct{})
	lost := make(chan error, receivers)
	var once sync.Once
	for i := 0; i < receivers; i++ {
		// a receiver that the server cuts off (slow consumer: more than max pending bytes waiting) ends the run at once
		nc, err := dial(url, nats.DisconnectErrHandler(func(_ *nats.Conn, err error) {
			lost <- fmt.Errorf("a receiver was disconnected (slow consumer?): %v", err)
		}))
		if err != nil {
			return err
		}
		defer nc.Close()
		handler := func(*nats.Msg) {
			if got.Add(1) == want {
				once.Do(func() { close(done) })
			}
		}
		var sub *nats.Subscription
		if queue {
			sub, err = nc.QueueSubscribe("bench.subject", "workers", handler)
		} else {
			sub, err = nc.Subscribe("bench.subject", handler)
		}
		if err != nil {
			return err
		}
		_ = sub.SetPendingLimits(-1, -1)
		if err := nc.Flush(); err != nil {
			return err
		}
	}
	pub, err := dial(url)
	if err != nil {
		return err
	}
	defer pub.Close()
	start := time.Now()
	for i := 0; i < n; i++ {
		if err := pub.Publish("bench.subject", payload); err != nil {
			return err
		}
	}
	if err := pub.Flush(); err != nil {
		return err
	}
	if receivers > 0 {
		select {
		case <-done:
		case err := <-lost:
			return fmt.Errorf("received %d of %d: %w", got.Load(), want, err)
		case <-time.After(120 * time.Second):
			return fmt.Errorf("received %d of %d", got.Load(), want)
		}
	}
	report("scenario=%s size=%d msgs=%d", start, n, len(payload), nil, scenarioName(receivers, queue))
	return nil
}

func scenarioName(receivers int, queue bool) string {
	switch {
	case receivers == 0:
		return "pub"
	case queue:
		return "queue"
	case receivers == 1:
		return "pubsub"
	default:
		return "fanout"
	}
}

func reqrep(url string, n int, payload []byte) error {
	srv, err := dial(url)
	if err != nil {
		return err
	}
	defer srv.Close()
	if _, err := srv.Subscribe("bench.service", func(m *nats.Msg) { _ = m.Respond(m.Data) }); err != nil {
		return err
	}
	if err := srv.Flush(); err != nil {
		return err
	}
	cl, err := dial(url)
	if err != nil {
		return err
	}
	defer cl.Close()
	lat := make([]time.Duration, 0, n)
	start := time.Now()
	for i := 0; i < n; i++ {
		t0 := time.Now()
		if _, err := cl.Request("bench.service", payload, 5*time.Second); err != nil {
			return err
		}
		lat = append(lat, time.Since(t0))
	}
	report("scenario=reqrep size=%d msgs=%d", start, n, len(payload), lat, "")
	return nil
}

// stream: create (or reuse) the stream and a pull consumer, publish with a PubAck each (pipelined: all replies to one inbox),
// then pull in batches of 256 and acknowledge every message.
func stream(url string, n int, payload []byte) error {
	nc, err := dial(url)
	if err != nil {
		return err
	}
	defer nc.Close()
	for _, req := range [][2]string{
		{"$GS.STREAM.DELETE.bench", ""},
		{"$GS.STREAM.CREATE.bench", `{"subjects":["bench.stream"]}`},
		{"$GS.CONSUMER.CREATE.bench.c", `{"max_in_flight":4096}`},
	} {
		if _, err := nc.Request(req[0], []byte(req[1]), 5*time.Second); err != nil {
			return fmt.Errorf("%s: %w", req[0], err)
		}
	}
	inbox := nats.NewInbox()
	acks := make(chan struct{}, 1)
	var got atomic.Int64
	sub, err := nc.Subscribe(inbox, func(*nats.Msg) {
		if got.Add(1) == int64(n) {
			acks <- struct{}{}
		}
	})
	if err != nil {
		return err
	}
	_ = sub.SetPendingLimits(-1, -1)
	start := time.Now()
	for i := 0; i < n; i++ {
		if err := nc.PublishRequest("bench.stream", inbox, payload); err != nil {
			return err
		}
	}
	select {
	case <-acks:
	case <-time.After(120 * time.Second):
		return fmt.Errorf("%d of %d PubAcks", got.Load(), n)
	}
	pubSecs := time.Since(start).Seconds()
	consumeStart := time.Now()
	consumed := 0
	for consumed < n {
		pull := nats.NewInbox()
		ch := make(chan *nats.Msg, 256)
		ps, err := nc.ChanSubscribe(pull, ch)
		if err != nil {
			return err
		}
		if err := nc.PublishRequest("$GS.CONSUMER.NEXT.bench.c", pull, []byte(`{"batch":256}`)); err != nil {
			return err
		}
		want := min(256, n-consumed)
		for i := 0; i < want; i++ {
			select {
			case m := <-ch:
				if err := nc.Publish(m.Reply, nil); err != nil {
					return err
				}
				consumed++
			case <-time.After(5 * time.Second):
				return fmt.Errorf("pull stalled at %d of %d", consumed, n)
			}
		}
		_ = ps.Unsubscribe()
	}
	if err := nc.Flush(); err != nil {
		return err
	}
	consumeSecs := time.Since(consumeStart).Seconds()
	fmt.Printf("scenario=stream size=%d msgs=%d secs=%.3f rate=%.0f consume_rate=%.0f\n",
		len(payload), n, pubSecs+consumeSecs, float64(n)/pubSecs, float64(n)/consumeSecs)
	return nil
}

func report(format string, start time.Time, n, size int, lat []time.Duration, name string) {
	secs := time.Since(start).Seconds()
	head := fmt.Sprintf(format, size, n)
	if name != "" {
		head = fmt.Sprintf(format, name, size, n)
	}
	line := fmt.Sprintf("%s secs=%.3f rate=%.0f", head, secs, float64(n)/secs)
	if len(lat) > 0 {
		sort.Slice(lat, func(i, j int) bool { return lat[i] < lat[j] })
		q := func(p float64) int64 { return lat[min(len(lat)-1, int(p*float64(len(lat))))].Microseconds() }
		line += fmt.Sprintf(" p50_us=%d p99_us=%d p999_us=%d", q(0.50), q(0.99), q(0.999))
	}
	fmt.Println(line)
}
