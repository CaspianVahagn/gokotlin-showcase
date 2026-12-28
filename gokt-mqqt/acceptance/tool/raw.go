package main

// Raw sessions: a script of bytes to send over TCP and of reads. The transcript (what the broker sent, closed connections,
// silences) is the result of a case. Notation:
//
//	open c                connect a TCP connection named c
//	mqtt c [id]           open c, send a clean 3.1.1 CONNECT with client id (default: c), read the CONNACK
//	mqtt5 c [id]          the same with 5.0 (no properties); only session present and reason of the CONNACK are printed
//	send c <bytes>        hex pairs, "raw", s"length prefixed string", [ ... ] remaining length + content, rep(n,hh)
//	expect c <bytes>      read a packet and compare, ?? matches any byte
//	recv c                read a packet into the transcript
//	connack c p rr        read a CONNACK, compare session present and reason
//	recvset c n           read n packets and print them sorted (order between them is free)
//	drain c 500ms         read until the connection is quiet that long (or closed), print sorted
//	silent c 300ms        nothing arrives
//	closed c              the broker closes the connection (packets before that are printed)
//	close c               close from the client side
//	sleep 1500ms          wait
//	health                a new subscriber and publisher still get a message through
//	profile auth          directive for run.sh

import (
	"bufio"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"sort"
	"strconv"
	"strings"
	"time"
)

type conn struct {
	c net.Conn
	r *bufio.Reader
}

const wait = 3 * time.Second

var healthN int

func runRaw(path string) bool {
	src, err := os.ReadFile(path)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	clients := map[string]*conn{}
	ok := true
	for n, line := range strings.Split(string(src), "\n") {
		line = strings.TrimSpace(line)
		if i := strings.Index(line, " #"); i >= 0 {
			line = strings.TrimSpace(line[:i])
		}
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		f := strings.Fields(line)
		cmd, name, rest := f[0], "", ""
		if len(f) > 1 {
			name = f[1]
		}
		if len(f) > 2 {
			rest = strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(line[len(cmd):]), name))
		}
		fail := func(format string, a ...any) {
			fmt.Printf("%s line %d: unexpected: %s\n", name, n+1, fmt.Sprintf(format, a...))
			ok = false
		}
		c := clients[name]
		switch cmd {
		case "profile":
			continue
		case "sleep":
			d, err := time.ParseDuration(name)
			if err != nil {
				fail("%v", err)
				continue
			}
			time.Sleep(d)
			continue
		case "health":
			healthN++
			fmt.Println("health " + health(healthN))
			continue
		case "open", "mqtt", "mqtt5":
			nc, err := net.DialTimeout("tcp", *addr, wait)
			if err != nil {
				fail("open: %v", err)
				continue
			}
			c = &conn{nc, bufio.NewReader(nc)}
			clients[name] = c
			fmt.Println(name, "open")
			if cmd == "open" {
				continue
			}
			id := name
			if rest != "" {
				id = rest
			}
			level, props := byte(4), []byte(nil)
			if cmd == "mqtt5" {
				level, props = 5, []byte{0}
			}
			body := append(str("MQTT"), level, 0x02, 0, 60)
			body = append(append(body, props...), str(id)...)
			c.write(packet(0x10, body))
			got, err := c.read(wait)
			if err != nil {
				fmt.Println(name, "<", describe(err))
				continue
			}
			if cmd == "mqtt5" {
				fmt.Println(name, "<", connack(got))
			} else {
				fmt.Println(name, "<", hexShow(got))
			}
			continue
		}
		if c == nil {
			fail("no client %q", name)
			continue
		}
		switch cmd {
		case "send":
			b, _, err := parseBytes(rest)
			if err != nil {
				fail("%v", err)
				continue
			}
			if err := c.write(b); err != nil {
				fmt.Println(name, "send error")
			}
		case "close":
			c.c.Close()
			fmt.Println(name, "close")
		case "recv", "expect", "connack":
			got, err := c.read(wait)
			if err != nil {
				fmt.Println(name, "<", describe(err))
				if cmd != "recv" {
					fail("expected %s, got %s", rest, describe(err))
				}
				continue
			}
			switch cmd {
			case "recv":
				fmt.Println(name, "<", hexShow(got))
			case "connack":
				line := connack(got)
				fmt.Println(name, "<", line)
				var p, r int
				if _, err := fmt.Sscanf(rest, "%d %x", &p, &r); err != nil || line != fmt.Sprintf("CONNACK present=%d reason=%02x", p, r) {
					fail("expected CONNACK %s", rest)
				}
			default:
				want, mask, err := parseBytes(rest)
				if err != nil {
					fail("%v", err)
					continue
				}
				masked := append([]byte(nil), got...)
				match := len(got) == len(want)
				for i := range want {
					if i < len(masked) && mask[i] {
						masked[i] = 0
					}
					if match && !mask[i] && got[i] != want[i] {
						match = false
					}
				}
				fmt.Println(name, "<", hexShow(masked))
				if !match {
					fail("expected %s", hexShow(want))
				}
			}
		case "recvset", "drain":
			var got []string
			end := ""
			limit, count := wait, 0
			if cmd == "recvset" {
				count, err = strconv.Atoi(rest)
			} else {
				limit, err = time.ParseDuration(rest)
			}
			if err != nil {
				fail("%v", err)
				continue
			}
			for cmd == "drain" || len(got) < count {
				p, err := c.read(limit)
				if err != nil {
					if !isTimeout(err) || cmd == "recvset" {
						end = describe(err)
					}
					break
				}
				got = append(got, hexShow(p))
			}
			sort.Strings(got)
			fmt.Printf("%s %s %d packets (sorted)\n", name, cmd, len(got))
			for _, g := range got {
				fmt.Println(name, "<", g)
			}
			if end != "" {
				fmt.Println(name, "<", end)
			}
		case "silent":
			d, err := time.ParseDuration(rest)
			if err != nil {
				fail("%v", err)
				continue
			}
			got, err := c.read(d)
			switch {
			case err == nil:
				fmt.Println(name, "<", hexShow(got), "(expected silence)")
			case isTimeout(err):
				fmt.Println(name, "silent")
			default:
				fmt.Println(name, "<", describe(err))
			}
		case "closed":
			deadline := time.Now().Add(wait)
			for {
				got, err := c.read(time.Until(deadline))
				if err == nil {
					fmt.Println(name, "<", hexShow(got))
					continue
				}
				fmt.Println(name, "<", describe(err))
				break
			}
		default:
			fail("unknown command %q", cmd)
		}
	}
	for _, c := range clients {
		c.c.Close()
	}
	return ok
}

// health proves that the broker still serves clients: a publish reaches a subscriber.
func health(n int) string {
	dial := func(id string) (*conn, error) {
		nc, err := net.DialTimeout("tcp", *addr, wait)
		if err != nil {
			return nil, err
		}
		c := &conn{nc, bufio.NewReader(nc)}
		body := append(str("MQTT"), 4, 2, 0, 60)
		c.write(packet(0x10, append(body, str(id)...)))
		_, err = c.read(wait)
		return c, err
	}
	sub, err := dial(fmt.Sprintf("health-sub-%d", n))
	if err != nil {
		return "failed: " + describe(err)
	}
	defer sub.c.Close()
	sub.write(packet(0x82, append(append([]byte{0, 1}, str("health/x")...), 0)))
	if _, err := sub.read(wait); err != nil {
		return "failed: " + describe(err)
	}
	pub, err := dial(fmt.Sprintf("health-pub-%d", n))
	if err != nil {
		return "failed: " + describe(err)
	}
	defer pub.c.Close()
	want := packet(0x30, append(str("health/x"), "alive"...))
	pub.write(want)
	got, err := sub.read(wait)
	if err != nil || string(got) != string(want) {
		return "failed: no delivery"
	}
	return "ok"
}

func str(s string) []byte { return append([]byte{byte(len(s) >> 8), byte(len(s))}, s...) }

func varint(n int) []byte {
	var l []byte
	for {
		d := byte(n % 128)
		n /= 128
		if n > 0 {
			d |= 0x80
		}
		l = append(l, d)
		if n == 0 {
			return l
		}
	}
}

func packet(first byte, body []byte) []byte {
	return append(append([]byte{first}, varint(len(body))...), body...)
}

func (c *conn) write(b []byte) error {
	c.c.SetWriteDeadline(time.Now().Add(wait))
	_, err := c.c.Write(b)
	return err
}

func (c *conn) read(d time.Duration) ([]byte, error) {
	if d <= 0 {
		d = time.Millisecond
	}
	c.c.SetReadDeadline(time.Now().Add(d))
	first, err := c.r.ReadByte()
	if err != nil {
		return nil, err
	}
	pk := []byte{first}
	length, mul := 0, 1
	for i := 0; ; i++ {
		b, err := c.r.ReadByte()
		if err != nil {
			return nil, err
		}
		pk = append(pk, b)
		length += int(b&0x7f) * mul
		mul *= 128
		if b&0x80 == 0 {
			break
		}
		if i == 3 {
			return nil, errors.New("remaining length longer than 4 bytes")
		}
	}
	body := make([]byte, length)
	if _, err := io.ReadFull(c.r, body); err != nil {
		return nil, err
	}
	return append(pk, body...), nil
}

// show is a packet in hex; a long one as its length, its first bytes and its SHA-256.
func hexShow(p []byte) string {
	if len(p) <= 200 {
		return hex.EncodeToString(p)
	}
	return fmt.Sprintf("%s.. len=%d sha256=%x", hex.EncodeToString(p[:16]), len(p), sha256.Sum256(p))
}

func connack(p []byte) string {
	if len(p) >= 4 && p[0] == 0x20 {
		i := 1
		for i < len(p) && p[i]&0x80 != 0 {
			i++
		}
		if i+2 < len(p) {
			return fmt.Sprintf("CONNACK present=%d reason=%02x", p[i+1]&1, p[i+2])
		}
	}
	return "not a CONNACK: " + hexShow(p)
}

func isTimeout(err error) bool {
	var ne net.Error
	return errors.As(err, &ne) && ne.Timeout()
}

func describe(err error) string {
	switch {
	case isTimeout(err):
		return "timeout"
	case errors.Is(err, io.EOF), errors.Is(err, io.ErrUnexpectedEOF), errors.Is(err, net.ErrClosed),
		strings.Contains(err.Error(), "reset by peer"), strings.Contains(err.Error(), "broken pipe"):
		return "closed"
	default:
		return "error " + err.Error()
	}
}

// parseBytes reads the byte notation; mask[i] is true where the pattern has ??.
func parseBytes(s string) ([]byte, []bool, error) {
	var b []byte
	var mask []bool
	var stack []int
	add := func(x ...byte) {
		b = append(b, x...)
		mask = append(mask, make([]bool, len(x))...)
	}
	for i := 0; i < len(s); {
		ch := s[i]
		switch {
		case ch == ' ' || ch == '\t':
			i++
		case ch == '[':
			stack = append(stack, len(b))
			i++
		case ch == ']':
			if len(stack) == 0 {
				return nil, nil, errors.New("] without [")
			}
			start := stack[len(stack)-1]
			stack = stack[:len(stack)-1]
			l := varint(len(b) - start)
			b = append(b[:start], append(l, b[start:]...)...)
			mask = append(mask[:start], append(make([]bool, len(l)), mask[start:]...)...)
			i++
		case strings.HasPrefix(s[i:], "rep("):
			end := strings.IndexByte(s[i:], ')')
			if end < 0 {
				return nil, nil, errors.New("unterminated rep(")
			}
			args := strings.Split(s[i+4:i+end], ",")
			if len(args) != 2 {
				return nil, nil, errors.New("rep(n,hh)")
			}
			n, err := strconv.Atoi(args[0])
			if err != nil {
				return nil, nil, err
			}
			h, err := hex.DecodeString(args[1])
			if err != nil {
				return nil, nil, err
			}
			for range n {
				add(h...)
			}
			i += end + 1
		case ch == '"' || (ch == 's' && i+1 < len(s) && s[i+1] == '"'):
			prefixed := ch == 's'
			if prefixed {
				i++
			}
			end := strings.IndexByte(s[i+1:], '"')
			if end < 0 {
				return nil, nil, errors.New("unterminated string")
			}
			text := s[i+1 : i+1+end]
			if prefixed {
				add(str(text)...)
			} else {
				add([]byte(text)...)
			}
			i += end + 2
		case ch == '?' && i+1 < len(s) && s[i+1] == '?':
			b = append(b, 0)
			mask = append(mask, true)
			i += 2
		default:
			j := i
			for j < len(s) && strings.IndexByte("0123456789abcdefABCDEF", s[j]) >= 0 {
				j++
			}
			if j == i || (j-i)%2 != 0 {
				return nil, nil, fmt.Errorf("bad byte notation at %q", s[i:])
			}
			h, err := hex.DecodeString(s[i:j])
			if err != nil {
				return nil, nil, err
			}
			add(h...)
			i = j
		}
	}
	if len(stack) != 0 {
		return nil, nil, errors.New("[ without ]")
	}
	return b, mask, nil
}
