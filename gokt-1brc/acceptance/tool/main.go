// Command tool writes the case directories of this data set: the input files (fixed seed, no random source outside it) and
// the list of runs of each case. A run is only listed when the original program answers it correctly, so the tool asks the
// original: it must exit 0, print the same bytes every time, and print the table of its own revision 1 up to the last
// printed digit.
//
//	go run . <original program> <cases dir>
package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"fmt"
	"math"
	"math/rand/v2"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

var (
	original string
	casesDir string
	rng      = rand.New(rand.NewPCG(20260701, 1))
)

var syllables = []string{"al", "ba", "cor", "den", "el", "fa", "gri", "hol", "in", "ka", "lu", "mar", "nor", "os", "pel", "qui", "ros", "sta", "tor", "ul", "ven", "wes", "xan", "yor", "zi"}

func name(minParts, maxParts int) string {
	var b strings.Builder
	n := minParts + rng.IntN(maxParts-minParts+1)
	for i := 0; i < n; i++ {
		b.WriteString(syllables[rng.IntN(len(syllables))])
	}
	s := b.String()
	return strings.ToUpper(s[:1]) + s[1:]
}

// names returns n different station names.
func names(n int) []string {
	seen := map[string]bool{}
	var out []string
	for len(out) < n {
		s := name(1, 5)
		if rng.IntN(8) == 0 {
			s += " " + name(1, 3)
		}
		if !seen[s] {
			seen[s] = true
			out = append(out, s)
		}
	}
	return out
}

func temp(tenths int) string {
	sign := ""
	if tenths < 0 {
		sign, tenths = "-", -tenths
	}
	return sign + strconv.Itoa(tenths/10) + "." + strconv.Itoa(tenths%10)
}

func line(station string, tenths int) string { return station + ";" + temp(tenths) + "\n" }

// measurements is a normal file: rows lines over the stations, every station at least once.
func measurements(stations []string, rows int) string {
	var b strings.Builder
	for i := 0; i < rows; i++ {
		k := rng.IntN(len(stations))
		if i < len(stations) {
			k = i
		}
		mean := (k*37)%500 - 150
		t := mean + int(rng.NormFloat64()*100)
		b.WriteString(line(stations[k], max(-999, min(999, t))))
	}
	return b.String()
}

// boundary is a file whose lines cross the 1 MiB block of the block readers: a newline, a ';' or a digit lands at byte 1<<20.
func boundary(at int) string {
	stations := names(50)
	var b strings.Builder
	for b.Len() < 1<<20-200 {
		b.WriteString(line(stations[rng.IntN(len(stations))], rng.IntN(1999)-999))
	}
	// One filler line of a chosen length puts the next line's start where we want it.
	const probe = "Boundaryville;-12.3\n"
	start := 1<<20 - at
	filler := start - b.Len() - len(";1.0\n")
	b.WriteString(strings.Repeat("f", min(filler, 90)) + ";1.0\n")
	for b.Len() < start {
		rest := start - b.Len()
		n := rest
		if rest > 80 {
			n = 40
		}
		b.WriteString(strings.Repeat("g", n-len(";1.0\n")) + ";1.0\n")
	}
	b.WriteString(probe)
	for b.Len() < 1<<20+40_000 {
		b.WriteString(line(stations[rng.IntN(len(stations))], rng.IntN(1999)-999))
	}
	return b.String()
}

func run(args ...string) (string, bool) {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	var out bytes.Buffer
	cmd := exec.CommandContext(ctx, original, args...)
	cmd.Stdout = &out
	err := cmd.Run()
	return out.String(), err == nil
}

var number = regexp.MustCompile(`-?\d+\.\d`)

// sameTable reports whether two station tables have the same names and no number differs by more than one in the last
// printed digit: the revisions that sum floating point values may round an exact half the other way than the integer ones.
func sameTable(a, b string) bool {
	if number.ReplaceAllString(a, "#") != number.ReplaceAllString(b, "#") {
		return false
	}
	x, y := number.FindAllString(a, -1), number.FindAllString(b, -1)
	for i := range x {
		p, _ := strconv.ParseFloat(x[i], 64)
		q, _ := strconv.ParseFloat(y[i], 64)
		if math.Abs(p-q) > 0.1001 {
			return false
		}
	}
	return true
}

// benchData is a file on which all ten revisions of the original agree, so that -benchall succeeds: names of six bytes
// (revision 10 loses short last lines), drawn again until no mean is an exact half.
func benchData() string {
	var stations []string
	for i := range 30 {
		stations = append(stations, fmt.Sprintf("Stn%03d", i))
	}
	file := filepath.Join(casesDir, "bench.tmp")
	defer os.Remove(file)
	for {
		data := measurements(stations, 3_000)
		check(os.WriteFile(file, []byte(data), 0o644))
		good := true
		for _, g := range []string{"1", "2", "3", "4", "8", "16", "32", "64"} {
			if _, ok := run("-benchall", "-goroutines="+g, file); !ok {
				good = false
				break
			}
		}
		if good {
			return data
		}
	}
}

// table writes a case whose runs are every revision the original answers correctly.
func table(group, caseName, input string, goroutines []int) {
	dir := filepath.Join(casesDir, group, caseName)
	check(os.MkdirAll(dir, 0o755))
	file := filepath.Join(dir, "input.txt")
	check(os.WriteFile(file, []byte(input), 0o644))
	truth, ok := run("-revision=1", file)
	if !ok {
		panic("original revision 1 fails on " + caseName)
	}
	var runs strings.Builder
	var left []string
	for rev := 1; rev <= 10; rev++ {
		counts := []int{0}
		if rev >= 8 {
			counts = goroutines
		}
		// first is the answer of this revision: every run of it must print the same bytes.
		first, haveFirst := "", false
		for _, g := range counts {
			args := []string{"-revision=" + strconv.Itoa(rev)}
			gs := "-"
			if g != 0 {
				gs = strconv.Itoa(g)
				args = append(args, "-goroutines="+gs)
			}
			args = append(args, file)
			good := true
			tries := 2
			if rev == 8 {
				tries = 20 // the parts arrive in any order, so their float sum may differ
			}
			same := func(out string, ok bool) bool {
				if !ok || !sameTable(out, truth) {
					return false
				}
				if !haveFirst {
					first, haveFirst = out, true
				}
				return out == first
			}
			// The default goroutine count is the CPU count of the machine: a case may only use it when the answer is the same for any count.
			if rev >= 8 && g == 0 {
				for n := 1; n <= 64 && good; n++ {
					good = same(run("-revision="+strconv.Itoa(rev), "-goroutines="+strconv.Itoa(n), file))
				}
			}
			for i := 0; i < tries && good; i++ {
				good = same(run(args...))
			}
			if good {
				fmt.Fprintf(&runs, "%d %s\n", rev, gs)
			} else {
				left = append(left, fmt.Sprintf("r%d/g%s", rev, gs))
			}
		}
	}
	check(os.WriteFile(filepath.Join(dir, "runs"), []byte(runs.String()), 0o644))
	if len(input) > 200_000 {
		var z bytes.Buffer
		w, _ := gzip.NewWriterLevel(&z, gzip.BestCompression)
		w.Write([]byte(input))
		check(w.Close())
		check(os.WriteFile(file+".gz", z.Bytes(), 0o644))
		check(os.Remove(file))
	}
	fmt.Printf("%s/%s: %d runs, left out: %s\n", group, caseName, strings.Count(runs.String(), "\n"), strings.Join(left, " "))
}

// command writes a case with its own arguments. {input} is the input file, {dir} a fresh temporary directory.
func command(group, caseName, input string, args ...string) {
	dir := filepath.Join(casesDir, group, caseName)
	check(os.MkdirAll(dir, 0o755))
	if input != "" {
		check(os.WriteFile(filepath.Join(dir, "input.txt"), []byte(input), 0o644))
	}
	check(os.WriteFile(filepath.Join(dir, "args"), []byte(strings.Join(args, "\n")+"\n"), 0o644))
}

func check(err error) {
	if err != nil {
		panic(err)
	}
}

func main() {
	original, casesDir = os.Args[1], os.Args[2]
	def := []int{0, 1, 3, 7, 64}
	par := []int{0, 1, 2, 3, 5, 16, 64}

	// Ordinary measurement files.
	table("measurements", "small-40-stations", measurements(names(40), 2_000), def)
	table("measurements", "medium-413-stations", measurements(names(413), 20_000), par)
	table("measurements", "large-413-stations", measurements(names(413), 150_000), par)
	table("measurements", "skewed-one-hot-station", strings.Repeat(line("Hotspot", 251), 5_000)+measurements(names(20), 500), def)

	// Hand-made edge files.
	table("edges", "one-line", "Hamburg;12.0\n", def)
	table("edges", "one-line-long-name", "Llanfairpwllgwyngyll;7.3\n", def)
	table("edges", "one-station", strings.Repeat("Reykjavik;-1.2\nReykjavik;3.4\nReykjavik;0.5\n", 100), def)
	table("edges", "negative-values", "Oslo;-5.0\nOslo;-15.5\nNuuk;-0.1\nNuuk;-99.9\nOslo;-0.1\n", def)
	table("edges", "zero-values", strings.Repeat("Zerograd;0.0\nPlusminus;0.1\nPlusminus;-0.1\n", 20), def)
	table("edges", "negative-zero-mean", strings.Repeat("Almost;-0.1\nAlmost;0.0\nAlmost;0.0\nAlmost;0.0\n", 20), def)
	table("edges", "negative-zero-input", "Minus;-0.0\nMinus;-0.0\nMixed;-0.0\nMixed;0.0\nMixed;1.0\n", def)
	table("edges", "rounding-halves", "Half;0.0\nHalf;0.1\nNegHalf;0.0\nNegHalf;-0.1\nQuarter;1.2\nQuarter;1.3\nThird;1.0\nThird;1.0\nThird;1.1\nThree;2.5\nThree;2.6\n", def)
	table("edges", "extremes", strings.Repeat("Hottest;99.9\nColdest;-99.9\nBoth;99.9\nBoth;-99.9\n", 50), def)
	table("edges", "every-temperature", func() string {
		var b strings.Builder
		for t := -999; t <= 999; t++ {
			b.WriteString(line("Ladder"+strconv.Itoa(((t+999)*7)%13), t))
		}
		return b.String()
	}(), par)
	table("edges", "name-of-1-byte", strings.Repeat("a;1.5\nb;-2.5\nZ;3.0\n7;4.0\n", 30), def)
	long := func(c string) string { return strings.Repeat(c, 100) }
	table("edges", "name-of-100-bytes", strings.Repeat(line(long("x"), 123)+line(long("y"), -45)+line(long("x"), 7), 200), []int{1, 2, 4})
	table("edges", "names-of-every-length", func() string {
		var b strings.Builder
		for round := 0; round < 20; round++ {
			for n := 1; n <= 100; n++ {
				b.WriteString(line(strings.Repeat("abcdefghij", 10)[:n], (n*13+round)%800-400))
			}
		}
		return b.String()
	}(), []int{1, 2, 4})
	table("edges", "shared-prefixes", func() string {
		var b strings.Builder
		for i := 0; i < 3_000; i++ {
			b.WriteString(line("Sanktgeorgen"+strconv.Itoa(rng.IntN(150)), rng.IntN(600)-300))
		}
		return b.String()
	}(), def)
	table("edges", "non-ascii-names", func() string {
		n := []string{"Zürich", "São Paulo", "İzmir", "Łódź", "Ürümqi", "Αθήνα", "Москва", "東京", "北京市", "서울", "القاهرة", "Reykjavík", "N'Djamena", "Washington, D.C.", "St. John's", "A=B/C", "{braces}", "percent %s %d", "tab\there", " leading", "trailing ", "😀 town", "e\u0301clair", "éclair", "Z", "z", "a", "A"}
		return measurements(n, 1_500)
	}(), def)
	table("edges", "control-bytes-in-names", strings.Repeat("a\x00b;1.0\nbell\x07;2.0\nx\x01;3.0\n", 20), def)
	table("edges", "names-not-utf8", strings.Repeat("Caf\xe9town;1.0\nZ\xfcrichberg;2.0\nPlainville;3.0\n", 20), def)
	table("edges", "stations-10000", measurements(names(10_000), 30_000), []int{0, 1, 4, 64})
	table("edges", "fewer-bytes-than-goroutines", "a;1.0\nb;2.0\n", []int{13, 32, 64})
	table("edges", "fewer-lines-than-goroutines", "Alphaville;1.0\nBetaburg;2.0\nGammatown;3.0\nDeltaport;4.0\nEpsilonia;5.0\n", []int{0, 2, 8, 64})
	table("edges", "empty-file", "", def)
	table("edges", "no-final-newline", measurements(names(10), 100)+"Lastville;42.0", def)
	table("edges", "crlf-line-ends", strings.ReplaceAll(measurements(names(10), 100), "\n", "\r\n"), def)
	table("edges", "trailing-blank-line", "Firstville;1.0\nSecondburg;2.0\nThirdtown;3.0\n\n", def)
	table("edges", "trailing-blank-line-large", measurements(names(97), 80_000)+"\n", []int{1})
	table("edges", "lines-without-separator", "# a comment line\nAlpha;1.0\n\nnot a measurement\nBeta;2.0\n", def)

	// Lines across the 1 MiB read block.
	table("block-boundary", "newline-is-last-byte-of-block", boundary(0), []int{0, 1, 2, 7})
	table("block-boundary", "block-ends-inside-name", boundary(5), []int{0, 1, 2, 7})
	table("block-boundary", "block-ends-before-separator", boundary(13), []int{0, 1, 2, 7})
	table("block-boundary", "block-ends-inside-number", boundary(17), []int{0, 1, 2, 7})
	table("block-boundary", "block-ends-before-newline", boundary(19), []int{0, 1, 2, 7})

	// Number forms that revisions 1, 2 and 8 (strconv.ParseFloat) accept.
	for _, f := range []struct{ name, value string }{
		{"plus-sign", "+1.5"}, {"exponent", "1e3"}, {"no-leading-digit", ".5"}, {"no-fraction", "5."}, {"integer", "42"},
		{"two-decimals", "1.25"}, {"hex", "0x1p4"}, {"nan", "NaN"}, {"nan-lower-case", "nan"}, {"inf-short", "Inf"},
		{"infinity", "-Infinity"}, {"underscore", "1_000.0"}, {"huge", "12345678901234567890.5"},
	} {
		for _, rev := range []string{"1", "2", "8"} {
			command("number-forms", f.name+"-r"+rev, "a;"+f.value+"\nb;1.0\n", "-revision="+rev, "-goroutines=1", "{input}")
		}
	}

	// Values the original rejects with a message and exit status 1.
	for _, f := range []struct{ name, value string }{
		{"leading-space", " 1.0"}, {"trailing-space", "1.0 "}, {"float-suffix", "1.0f"}, {"empty", ""}, {"word", "warm"},
		{"decimal-comma", "1,5"}, {"second-separator", "1;2"}, {"out-of-range", "1e400"},
	} {
		for _, rev := range []string{"1", "2"} {
			command("bad-input", f.name+"-r"+rev, "a;1.0\nb;"+f.value+"\n", "-revision="+rev, "{input}")
		}
	}

	// The command line.
	ok := "Paris;10.0\nLyon;-3.5\nParis;20.5\n"
	command("command-line", "default-revision", ok, "{input}")
	command("command-line", "double-dash-flags", ok, "--revision=3", "--goroutines=2", "{input}")
	command("command-line", "space-separated-flags", ok, "-revision", "9", "-goroutines", "2", "{input}")
	command("command-line", "flags-after-file-are-ignored", ok, "{input}", "-revision=99")
	command("command-line", "second-file-ignored", ok, "{input}", "does-not-exist")
	command("command-line", "help", "", "-h")
	command("command-line", "no-arguments", "")
	command("command-line", "no-input-file", "", "-revision=3")
	command("command-line", "revision-0", ok, "-revision=0", "{input}")
	command("command-line", "revision-11", ok, "-revision=11", "{input}")
	command("command-line", "revision-negative", ok, "-revision=-1", "{input}")
	command("command-line", "revision-not-a-number", ok, "-revision=ten", "{input}")
	command("command-line", "goroutines-not-a-number", ok, "-goroutines=many", "{input}")
	command("command-line", "unknown-flag", ok, "-fast", "{input}")
	command("command-line", "missing-input-file", "", "does-not-exist.txt")
	command("command-line", "cpuprofile", ok, "-cpuprofile={dir}/cpu.prof", "{input}")
	command("command-line", "cpuprofile-unwritable", ok, "-cpuprofile={dir}/no/such/cpu.prof", "{input}")
	command("command-line", "benchall", benchData(), "-benchall", "{input}")
	command("command-line", "benchall-goroutines-3", benchData(), "-benchall", "-goroutines=3", "{input}")
	command("command-line", "benchall-revisions-disagree", "Minus;-0.0\n", "-benchall", "-goroutines=1", "{input}")
}
