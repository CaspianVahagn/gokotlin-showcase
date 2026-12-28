// sessionrun plays one scripted MQTT session (tools/sessions/*.mqs) against a broker over raw TCP and prints the transcript
// of what the broker sent. scripts/parity.sh runs every session against mochi-ref and gokt-mqqt and compares the transcripts.
//
//	go run ./tools/sessionrun -addr localhost:11883 tools/sessions/connect-ok.mqs
//
// Session lines (tools/sessions/README.md):
//
//	open c1                         connect client c1
//	send c1 <bytes>                 send bytes: hex pairs, "raw text", s"length-prefixed UTF-8", [ ... ] = remaining length + content
//	expect c1 <bytes>               read one packet and compare; ?? matches any byte (and is ?? in the transcript)
//	recv c1                         read one packet into the transcript
//	connack c1 <present> <reason>   read a CONNACK and compare session present and reason, not its properties (5.0: the
//	                                properties a broker announces differ, see tools/sessions/connect-v5.mqs)
//	silent c1 300ms                 nothing arrives for that long
//	closed c1                       the broker closes the connection (within 3 s)
//	close c1                        close the connection from the client side
//	sleep 1500ms                    wait (keep-alive expiry, will delay)
//	profile auth                    a directive for scripts/parity.sh (ignored here)
//
// Exit status 1 when an expectation fails (the transcript says where).
package main

import (
	"bufio"
	"encoding/hex"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"os"
	"strings"
	"time"
)

type client struct {
	conn net.Conn
	r    *bufio.Reader
}

func main() {
	addr := flag.String("addr", "localhost:1883", "broker address")
	timeout := flag.Duration("timeout", 3*time.Second, "how long recv / expect / closed wait")
	flag.Parse()
	if flag.NArg() != 1 {
		fmt.Fprintln(os.Stderr, "usage: sessionrun -addr host:port session.mqs")
		os.Exit(2)
	}
	src, err := os.ReadFile(flag.Arg(0))
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	clients := map[string]*client{}
	failed := false
	out := bufio.NewWriter(os.Stdout)
	defer out.Flush()
	for n, line := range strings.Split(string(src), "\n") {
		line = strings.TrimSpace(line)
		if i := strings.Index(line, " #"); i >= 0 {
			line = strings.TrimSpace(line[:i])
		}
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		fields := strings.Fields(line)
		cmd, name := fields[0], ""
		if len(fields) > 1 {
			name = fields[1]
		}
		rest := ""
		if len(fields) > 2 {
			rest = strings.Join(fields[2:], " ")
		}
		fail := func(format string, a ...any) {
			fmt.Fprintf(out, "%s line %d: FAIL %s\n", name, n+1, fmt.Sprintf(format, a...))
			failed = true
		}
		c := clients[name]
		switch cmd {
		case "profile":
		case "sleep":
			d, err := time.ParseDuration(name)
			if err != nil {
				fail("%v", err)
				continue
			}
			time.Sleep(d)
		case "open":
			conn, err := net.Dial("tcp", *addr)
			if err != nil {
				fail("open: %v", err)
				continue
			}
			clients[name] = &client{conn, bufio.NewReader(conn)}
			fmt.Fprintf(out, "%s open\n", name)
		case "send", "expect", "recv", "connack", "silent", "closed", "close":
			if c == nil {
				fail("%s: no client %q (open it first)", cmd, name)
				continue
			}
			switch cmd {
			case "send":
				b, _, err := parseBytes(rest)
				if err != nil {
					fail("%v", err)
					continue
				}
				if _, err := c.conn.Write(b); err != nil {
					fmt.Fprintf(out, "%s send error\n", name)
				}
			case "close":
				c.conn.Close()
				fmt.Fprintf(out, "%s close\n", name)
			case "connack":
				got, err := c.readPacket(*timeout)
				if err != nil {
					fmt.Fprintf(out, "%s < %s\n", name, describe(err))
					fail("expected CONNACK %s, got %s", rest, describe(err))
					continue
				}
				// fixed header, remaining length (< 128 for a CONNACK), flags, reason
				line := "malformed"
				if len(got) >= 4 && got[0] == 0x20 {
					line = fmt.Sprintf("CONNACK present=%d reason=%02x", got[2]&1, got[3])
				}
				fmt.Fprintf(out, "%s < %s\n", name, line)
				var present, reason int
				if _, err := fmt.Sscanf(rest, "%d %x", &present, &reason); err != nil || line != fmt.Sprintf("CONNACK present=%d reason=%02x", present, reason) {
					fail("expected CONNACK %s, got %s", rest, line)
				}
			case "recv", "expect":
				got, err := c.readPacket(*timeout)
				if err != nil {
					fmt.Fprintf(out, "%s < %s\n", name, describe(err))
					if cmd == "expect" {
						fail("expected %s, got %s", rest, describe(err))
					}
					continue
				}
				if cmd == "recv" {
					fmt.Fprintf(out, "%s < %s\n", name, hex.EncodeToString(got))
					continue
				}
				want, mask, err := parseBytes(rest)
				if err != nil {
					fail("%v", err)
					continue
				}
				fmt.Fprintf(out, "%s < %s\n", name, masked(got, mask, len(want)))
				if !matches(got, want, mask) {
					fail("expected %s, got %s", hex.EncodeToString(want), hex.EncodeToString(got))
				}
			case "silent":
				d, err := time.ParseDuration(rest)
				if err != nil {
					fail("%v", err)
					continue
				}
				got, err := c.readPacket(d)
				switch {
				case err == nil:
					fmt.Fprintf(out, "%s < %s\n", name, hex.EncodeToString(got))
					fail("expected silence")
				case isTimeout(err):
					fmt.Fprintf(out, "%s silent\n", name)
				default:
					fmt.Fprintf(out, "%s < %s\n", name, describe(err))
					fail("expected silence, got %s", describe(err))
				}
			case "closed":
				deadline := time.Now().Add(*timeout)
				for {
					got, err := c.readPacket(time.Until(deadline))
					if err == nil {
						fmt.Fprintf(out, "%s < %s\n", name, hex.EncodeToString(got)) // a DISCONNECT (5.0) before the close
						continue
					}
					fmt.Fprintf(out, "%s < %s\n", name, describe(err))
					if isTimeout(err) {
						fail("expected the connection to close")
					}
					break
				}
			}
		default:
			fail("unknown command %q", cmd)
		}
	}
	for _, c := range clients {
		c.conn.Close()
	}
	if failed {
		out.Flush()
		os.Exit(1)
	}
}

func isTimeout(err error) bool {
	var ne net.Error
	return errors.As(err, &ne) && ne.Timeout()
}

func describe(err error) string {
	switch {
	case isTimeout(err):
		return "timeout"
	case errors.Is(err, io.EOF), errors.Is(err, io.ErrUnexpectedEOF), errors.Is(err, net.ErrClosed), strings.Contains(err.Error(), "reset by peer"):
		return "closed"
	default:
		return "error " + err.Error()
	}
}

// readPacket reads one MQTT packet: the fixed header byte, the remaining length varint and the body.
func (c *client) readPacket(d time.Duration) ([]byte, error) {
	c.conn.SetReadDeadline(time.Now().Add(d))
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

// parseBytes reads the byte notation of a session line; mask[i] is true where the pattern has ??.
func parseBytes(s string) ([]byte, []bool, error) {
	var b []byte
	var mask []bool
	var stack []int // start offsets of open [ ... ] groups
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
			n := len(b) - start
			var l []byte
			for {
				d := byte(n % 128)
				n /= 128
				if n > 0 {
					d |= 0x80
				}
				l = append(l, d)
				if n == 0 {
					break
				}
			}
			b = append(b[:start], append(l, b[start:]...)...)
			mask = append(mask[:start], append(make([]bool, len(l)), mask[start:]...)...)
			i++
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
				b = append(b, byte(len(text)>>8), byte(len(text)))
				mask = append(mask, false, false)
			}
			b = append(b, text...)
			mask = append(mask, make([]bool, len(text))...)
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
			b = append(b, h...)
			mask = append(mask, make([]bool, len(h))...)
			i = j
		}
	}
	if len(stack) != 0 {
		return nil, nil, errors.New("[ without ]")
	}
	return b, mask, nil
}

func matches(got, want []byte, mask []bool) bool {
	if len(got) != len(want) {
		return false
	}
	for i := range want {
		if !mask[i] && got[i] != want[i] {
			return false
		}
	}
	return true
}

// masked is the received packet with the ?? positions of the pattern blanked, so that both brokers' transcripts compare.
func masked(got []byte, mask []bool, n int) string {
	var sb strings.Builder
	for i, x := range got {
		if i < n && mask[i] {
			sb.WriteString("??")
		} else {
			fmt.Fprintf(&sb, "%02x", x)
		}
	}
	return sb.String()
}
