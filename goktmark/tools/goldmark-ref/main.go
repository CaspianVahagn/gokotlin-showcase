// goldmark-ref converts Markdown to HTML with the upstream goldmark (v2.2.0, reference/goldmark).
//
//	goldmark-ref [flags] [file]      reads stdin without a file, writes HTML to stdout
//	goldmark-ref -bench N [file]     converts the input N times in-process and prints one line:
//	                                 bytes=<input size> n=<N> ns/op=<ns per conversion> MB/s=<input MB per second> allocs/op=<mallocs per conversion> B/op=<bytes allocated per conversion>
//
// The goktmark CLI copies this flag set and the bench line exactly: acceptance/record.sh records the expected results with this
// program and scripts/bench.sh compares the bench lines. A bench conversion is parse + render into a reused buffer (the parser and
// the renderer are built once); one extra conversion before the measured ones is not counted. MB is 10^6 bytes.
package main

import (
	"bytes"
	"flag"
	"fmt"
	"io"
	"os"
	"runtime"
	"time"

	"github.com/yuin/goldmark/v2/extension"
	"github.com/yuin/goldmark/v2/parser"
	"github.com/yuin/goldmark/v2/renderer"
	"github.com/yuin/goldmark/v2/renderer/html"
)

func main() {
	unsafe := flag.Bool("unsafe", false, "render raw HTML and dangerous URLs")
	xhtml := flag.Bool("xhtml", false, "render <br /> and <hr /> (XHTML) instead of <br> and <hr>")
	hardwraps := flag.Bool("hardwraps", false, "render soft line breaks as <br>")
	gfm := flag.Bool("gfm", false, "GitHub Flavored Markdown: table, strikethrough, linkify, task list")
	footnote := flag.Bool("footnote", false, "footnote extension")
	deflist := flag.Bool("deflist", false, "definition list extension")
	typographer := flag.Bool("typographer", false, "typographer extension")
	autoheadingid := flag.Bool("autoheadingid", false, "automatic heading ids")
	attribute := flag.Bool("attribute", false, "custom attributes {#id .class key=value}")
	bench := flag.Int("bench", 0, "convert the input N times in-process and print the statistics line")
	flag.Parse()

	var input []byte
	var err error
	switch flag.NArg() {
	case 0:
		input, err = io.ReadAll(os.Stdin)
	case 1:
		input, err = os.ReadFile(flag.Arg(0))
	default:
		fmt.Fprintln(os.Stderr, "usage: goldmark-ref [flags] [file]")
		os.Exit(2)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}

	var popts []parser.Option
	var ropts []html.Option
	if *attribute {
		popts = append(popts, parser.WithAttribute())
	}
	if *autoheadingid {
		popts = append(popts, parser.WithAutoHeadingID())
	}
	if *unsafe {
		ropts = append(ropts, html.WithUnsafe())
	}
	if *xhtml {
		ropts = append(ropts, html.WithXHTML())
	}
	if *hardwraps {
		ropts = append(ropts, html.WithHardWraps())
	}
	if *gfm {
		popts = append(popts, parser.WithExtensions(extension.NewGFMParser()))
		ropts = append(ropts, html.WithExtensions(extension.NewGFMHTMLRenderer()))
	}
	if *footnote {
		popts = append(popts, parser.WithExtensions(extension.NewFootnoteParser()))
		ropts = append(ropts, html.WithExtensions(extension.NewFootnoteHTMLRenderer()))
	}
	if *deflist {
		popts = append(popts, parser.WithExtensions(extension.NewDefinitionListParser()))
		ropts = append(ropts, html.WithExtensions(extension.NewDefinitionListHTMLRenderer()))
	}
	if *typographer {
		popts = append(popts, parser.WithExtensions(extension.NewTypographerParser()))
	}
	p := parser.New(popts...)
	r := html.New(ropts...)

	if *bench > 0 {
		runBench(p, r, input, *bench)
		return
	}
	var out bytes.Buffer
	if err := convert(p, r, input, &out); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	if _, err := os.Stdout.Write(out.Bytes()); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}

func convert(p parser.Parser, r renderer.Renderer[io.Writer], source []byte, out *bytes.Buffer) error {
	out.Reset()
	return r.Render(out, source, p.Parse(source))
}

func runBench(p parser.Parser, r renderer.Renderer[io.Writer], input []byte, n int) {
	var out bytes.Buffer
	if err := convert(p, r, input, &out); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	var before, after runtime.MemStats
	runtime.GC()
	runtime.ReadMemStats(&before)
	start := time.Now()
	for i := 0; i < n; i++ {
		if err := convert(p, r, input, &out); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
	}
	elapsed := time.Since(start)
	runtime.ReadMemStats(&after)
	nsPerOp := elapsed.Nanoseconds() / int64(n)
	mbPerSec := float64(len(input)) * float64(n) / elapsed.Seconds() / 1e6
	fmt.Printf("bytes=%d n=%d ns/op=%d MB/s=%.2f allocs/op=%d B/op=%d\n",
		len(input), n, nsPerOp, mbPerSec,
		(after.Mallocs-before.Mallocs)/uint64(n), (after.TotalAlloc-before.TotalAlloc)/uint64(n))
}
