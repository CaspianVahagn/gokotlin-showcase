// Command parity runs scripted NATS protocol sessions (tools/sessions/*.txt) against one server and writes a normalised
// transcript per session, so that two servers can be compared byte for byte (scripts/parity.sh).
//
// Session format, one directive per line ('#' starts a comment line, blank lines are ignored):
//
//	@profile <name>      the server profile the session needs (read by scripts/parity.sh, ignored here)
//	<c>> <text>          send <text> + CRLF on connection <c> (a single letter; opened on first use, its INFO is read first)
//	<c>>- <text>         send <text> without CRLF (split ops); escapes \r \n \t \\ \xHH work in both forms
//	<c>?                 sync: send PING and record everything up to our PONG
//	<c>.                 record everything until the server closes the connection
//	<c>x                 close the connection from the client side
//
// Normalisation: an INFO line becomes `INFO {k=v ...}` over a fixed key list, with volatile values (ids, versions, nonce,
// ports) replaced by '*'.
package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

// INFO keys that are compared; the volatile ones are compared for presence only.
var infoKeys = []string{"auth_required", "connect_info", "headers", "ldm", "max_payload", "proto", "tls_required"}
var volatileKeys = []string{"client_id", "client_ip", "go", "host", "nonce", "port", "server_id", "version"}

type conn struct {
	c   net.Conn
	r   *bufio.Reader
	out *bytes.Buffer
}

func main() {
	addr := flag.String("addr", "127.0.0.1:14222", "server address")
	outDir := flag.String("out", "results/parity-out", "directory for the transcripts")
	timeout := flag.Duration("timeout", 2*time.Second, "read timeout of a sync")
	flag.Parse()
	if err := os.MkdirAll(*outDir, 0o755); err != nil {
		fail(err)
	}
	for _, path := range flag.Args() {
		transcript, err := run(path, *addr, *timeout)
		if err != nil {
			transcript = append(transcript, []byte("ERROR "+err.Error()+"\n")...)
		}
		name := strings.TrimSuffix(filepath.Base(path), filepath.Ext(path))
		if err := os.WriteFile(filepath.Join(*outDir, name+".txt"), transcript, 0o644); err != nil {
			fail(err)
		}
	}
}

func fail(err error) {
	fmt.Fprintln(os.Stderr, "parity:", err)
	os.Exit(1)
}

func run(path, addr string, timeout time.Duration) ([]byte, error) {
	src, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	conns := map[byte]*conn{}
	var order []byte
	defer func() {
		for _, c := range conns {
			if c.c != nil {
				c.c.Close()
			}
		}
	}()
	var transcript bytes.Buffer
	get := func(id byte) (*conn, error) {
		if c, ok := conns[id]; ok {
			return c, nil
		}
		nc, err := net.DialTimeout("tcp", addr, timeout)
		if err != nil {
			return nil, err
		}
		c := &conn{c: nc, r: bufio.NewReader(nc), out: &bytes.Buffer{}}
		conns[id] = c
		order = append(order, id)
		nc.SetReadDeadline(time.Now().Add(timeout))
		line, err := c.r.ReadString('\n')
		if err != nil {
			return nil, fmt.Errorf("conn %c: no INFO: %v", id, err)
		}
		fmt.Fprintf(&transcript, "%c< %s\n", id, normalise(line))
		return c, nil
	}
	for n, raw := range strings.Split(string(src), "\n") {
		line := strings.TrimRight(raw, "\r")
		if line == "" || line[0] == '#' || line[0] == '@' {
			continue
		}
		if len(line) < 2 {
			return transcript.Bytes(), fmt.Errorf("%s:%d: bad directive %q", path, n+1, line)
		}
		c, err := get(line[0])
		if err != nil {
			return transcript.Bytes(), err
		}
		id := line[0]
		switch {
		case strings.HasPrefix(line[1:], ">- "):
			write(c, unescape(line[4:]))
		case strings.HasPrefix(line[1:], "> "):
			write(c, unescape(line[3:])+"\r\n")
		case line[1:] == ">":
			write(c, "\r\n")
		case line[1:] == "?":
			write(c, "PING\r\n")
			readUntil(c, timeout, true)
			record(&transcript, id, c)
		case line[1:] == ".":
			readUntil(c, timeout, false)
			record(&transcript, id, c)
		case line[1:] == "x":
			c.c.Close()
			c.c = nil
		default:
			return transcript.Bytes(), fmt.Errorf("%s:%d: bad directive %q", path, n+1, line)
		}
	}
	return transcript.Bytes(), nil
}

func write(c *conn, s string) {
	if c.c == nil {
		return
	}
	c.c.SetWriteDeadline(time.Now().Add(2 * time.Second))
	c.c.Write([]byte(s))
}

// readUntil reads lines into c.out until our PONG (pong) or EOF; a timeout is recorded.
func readUntil(c *conn, timeout time.Duration, pong bool) {
	if c.c == nil {
		c.out.WriteString("<closed>\n")
		return
	}
	c.c.SetReadDeadline(time.Now().Add(timeout))
	for {
		line, err := c.r.ReadString('\n')
		if line != "" {
			if pong && line == "PONG\r\n" {
				return
			}
			c.out.WriteString(normalise(line) + "\n")
			// a MSG / HMSG line is followed by its payload: read it by size, so that a payload line "PONG" is not our PONG
			if size, ok := payloadSize(line); ok {
				payload := make([]byte, size+2)
				if _, err := io.ReadFull(c.r, payload); err != nil {
					c.out.WriteString("<short payload>\n")
					return
				}
				c.out.WriteString(strconv.Quote(string(payload)) + "\n")
			}
		}
		if err != nil {
			if ne, ok := err.(net.Error); ok && ne.Timeout() {
				c.out.WriteString("<timeout>\n")
			} else {
				c.out.WriteString("<eof>\n")
			}
			return
		}
	}
}

func payloadSize(line string) (int, bool) {
	f := strings.Fields(line)
	if len(f) < 4 || (f[0] != "MSG" && f[0] != "HMSG") {
		return 0, false
	}
	n, err := strconv.Atoi(f[len(f)-1])
	return n, err == nil
}

func record(t *bytes.Buffer, id byte, c *conn) {
	for _, l := range strings.SplitAfter(c.out.String(), "\n") {
		if l != "" {
			fmt.Fprintf(t, "%c< %s", id, l)
		}
	}
	c.out.Reset()
}

func normalise(line string) string {
	line = strings.TrimRight(line, "\r\n")
	if !strings.HasPrefix(line, "INFO ") {
		return strconv.Quote(line)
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
			if i+2 < len(s) {
				if v, err := strconv.ParseUint(s[i+1:i+3], 16, 8); err == nil {
					b.WriteByte(byte(v))
					i += 2
					continue
				}
			}
			b.WriteString(`\x`)
		default:
			b.WriteByte(s[i])
		}
	}
	return b.String()
}
