package main

// Raw sessions: lines of the NATS protocol sent over TCP and everything the server answers. A connection is one letter and
// is opened on first use (its INFO is read first).
//
//	@profile <name>   server settings the session needs (read by run.sh)
//	a> <text>         send <text> and CRLF
//	a>- <text>        send <text> without CRLF; escapes \r \n \t \\ \xHH work in both forms, \{N:c} is N times the byte c
//	a?                send PING and record everything up to the PONG
//	a??               the same with the received lines and messages sorted (order between publishers is free)
//	a.                record everything until the server closes the connection
//	a~                record everything until the connection is quiet for 500 ms (or closed)
//	ax                close the connection from the client side
//	sleep <duration>
//	health            a new publisher and subscriber still get a message through

import (
	"bufio"
	"crypto/sha256"
	"encoding/json"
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

var infoKeys = []string{"auth_required", "headers", "ldm", "max_payload", "proto", "tls_required"}
var volatileKeys = []string{"client_id", "client_ip", "go", "host", "port", "server_id", "version"}

type conn struct {
	c net.Conn
	r *bufio.Reader
}

const wait = 3 * time.Second

func dial() (*conn, string, error) {
	c, err := net.DialTimeout("tcp", *addr, wait)
	if err != nil {
		return nil, "", err
	}
	x := &conn{c, bufio.NewReaderSize(c, 1<<16)}
	c.SetReadDeadline(time.Now().Add(wait))
	info, err := x.r.ReadString('\n')
	return x, info, err
}

func runRaw(path string) {
	src, err := os.ReadFile(path)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	conns := map[byte]*conn{}
	health := 0
	for _, raw := range strings.Split(string(src), "\n") {
		line := strings.TrimRight(raw, "\r")
		if line == "" || line[0] == '#' || line[0] == '@' {
			continue
		}
		if d, ok := strings.CutPrefix(line, "sleep "); ok {
			x, _ := time.ParseDuration(d)
			time.Sleep(x)
			continue
		}
		if line == "health" {
			health++
			fmt.Println("health " + checkHealth(health))
			continue
		}
		id := line[0]
		c, ok := conns[id]
		if !ok {
			var info string
			c, info, err = dial()
			if err != nil {
				fmt.Printf("%c< no connection: %s\n", id, describe(err))
				continue
			}
			conns[id] = c
			fmt.Printf("%c< %s\n", id, normalise(info))
		}
		switch rest := line[1:]; {
		case strings.HasPrefix(rest, ">- "):
			c.write(unescape(line[4:]))
		case strings.HasPrefix(rest, "> "):
			c.write(unescape(line[3:]) + "\r\n")
		case rest == ">":
			c.write("\r\n")
		case rest == "?" || rest == "??":
			c.write("PING\r\n")
			got := c.collect(wait, true)
			if rest == "??" {
				sort.Strings(got)
			}
			printAll(id, got)
		case rest == ".":
			printAll(id, c.collect(wait, false))
		case rest == "~":
			got := c.collect(500*time.Millisecond, false)
			if n := len(got); n > 0 && got[n-1] == "<timeout>" {
				got[n-1] = "<open>"
			}
			printAll(id, got)
		case rest == "x":
			c.c.Close()
			fmt.Printf("%c closed by the client\n", id)
		default:
			fmt.Println("bad directive:", line)
		}
	}
	for _, c := range conns {
		c.c.Close()
	}
}

func printAll(id byte, got []string) {
	for _, l := range got {
		fmt.Printf("%c< %s\n", id, l)
	}
}

func (c *conn) write(s string) {
	c.c.SetWriteDeadline(time.Now().Add(wait))
	// a failed send is not printed: whether it fails depends on how fast the server closed, what matters is what it says
	io.WriteString(c.c, s)
}

// collect reads until our PONG (pong) or the end of the connection; one entry per line, a message with its payload is one entry.
func (c *conn) collect(timeout time.Duration, pong bool) []string {
	var out []string
	for {
		c.c.SetReadDeadline(time.Now().Add(timeout))
		line, err := c.r.ReadString('\n')
		if line != "" {
			if pong && line == "PONG\r\n" {
				return out
			}
			entry := normalise(line)
			if size, ok := payloadSize(line); ok {
				p := make([]byte, size+2)
				if _, err := io.ReadFull(c.r, p); err != nil {
					return append(out, entry+" <short payload>")
				}
				entry += " " + text(string(p))
			}
			out = append(out, entry)
		}
		if err != nil {
			return append(out, "<"+describe(err)+">")
		}
	}
}

func text(s string) string {
	if len(s) <= 300 {
		return strconv.Quote(s)
	}
	return fmt.Sprintf("len=%d sha256=%x", len(s), sha256.Sum256([]byte(s)))
}

func payloadSize(line string) (int, bool) {
	f := strings.Fields(line)
	if len(f) < 4 || (f[0] != "MSG" && f[0] != "HMSG") {
		return 0, false
	}
	n, err := strconv.Atoi(f[len(f)-1])
	return n, err == nil && n >= 0
}

func normalise(line string) string {
	line = strings.TrimRight(line, "\r\n")
	if !strings.HasPrefix(line, "INFO ") {
		return text(line)
	}
	var info map[string]any
	if err := json.Unmarshal([]byte(line[5:]), &info); err != nil {
		return "INFO <bad json>"
	}
	var parts []string
	for _, k := range infoKeys {
		if v, ok := info[k]; ok {
			b, _ := json.Marshal(v)
			parts = append(parts, k+"="+string(b))
		}
	}
	for _, k := range volatileKeys {
		if _, ok := info[k]; ok {
			parts = append(parts, k+"=*")
		}
	}
	sort.Strings(parts)
	return "INFO {" + strings.Join(parts, " ") + "}"
}

func describe(err error) string {
	var ne net.Error
	switch {
	case errors.As(err, &ne) && ne.Timeout():
		return "timeout"
	case errors.Is(err, io.EOF), errors.Is(err, io.ErrUnexpectedEOF), strings.Contains(err.Error(), "reset by peer"):
		return "eof"
	default:
		return "error " + err.Error()
	}
}

func unescape(s string) string {
	var b strings.Builder
	for i := 0; i < len(s); i++ {
		if s[i] != '\\' || i+1 == len(s) {
			b.WriteByte(s[i])
			continue
		}
		i++
		switch s[i] {
		case 'r':
			b.WriteByte('\r')
		case 'n':
			b.WriteByte('\n')
		case 't':
			b.WriteByte('\t')
		case 'x':
			v, err := strconv.ParseUint(s[i+1:min(i+3, len(s))], 16, 8)
			if err == nil {
				b.WriteByte(byte(v))
				i += 2
				continue
			}
			b.WriteString(`\x`)
		case '{':
			end := strings.IndexByte(s[i:], '}')
			n, c, ok := strings.Cut(s[i+1:i+end], ":")
			count, err := strconv.Atoi(n)
			if ok && err == nil {
				b.WriteString(strings.Repeat(c, count))
			}
			i += end
		default:
			b.WriteByte(s[i])
		}
	}
	return b.String()
}

func checkHealth(n int) string {
	s, _, err := dial()
	if err != nil {
		return "failed: " + describe(err)
	}
	defer s.c.Close()
	subject := fmt.Sprintf("health.%d", n)
	s.write("CONNECT {\"verbose\":false}\r\nSUB " + subject + " 1\r\nPING\r\n")
	s.collect(wait, true)
	p, _, err := dial()
	if err != nil {
		return "failed: " + describe(err)
	}
	defer p.c.Close()
	p.write("CONNECT {\"verbose\":false}\r\nPUB " + subject + " 5\r\nalive\r\nPING\r\n")
	p.collect(wait, true)
	s.write("PING\r\n")
	got := s.collect(wait, true)
	if len(got) != 1 || !strings.HasSuffix(got[0], `"alive\r\n"`) {
		return fmt.Sprintf("failed: %v", got)
	}
	return "ok"
}
