// blockspec writes testdata/spec-blocks.json: upstream goldmark's HTML for every CommonMark spec example when the parser has
// only the block parsers and the link reference transformer (no inline parsers), rendered with WithXHTML and WithUnsafe as
// upstream's spec test does. A test compares the port against it: the block structure, byte for byte. Run from this directory:
// go run .
package main

import (
	"bytes"
	"encoding/json"
	"os"

	"github.com/yuin/goldmark/v2/parser"
	"github.com/yuin/goldmark/v2/renderer/html"
	"github.com/yuin/goldmark/v2/util"
)

type specCase struct {
	Markdown string `json:"markdown"`
	Example  int    `json:"example"`
}

type blockCase struct {
	Example int    `json:"example"`
	HTML    string `json:"html"`
}

func main() {
	bs, err := os.ReadFile("../../testdata/spec.json")
	if err != nil {
		panic(err)
	}
	var cases []specCase
	if err := json.Unmarshal(bs, &cases); err != nil {
		panic(err)
	}
	p := parser.New(
		parser.WithDefaultParsers(false),
		parser.WithBlockParsers(
			util.Prioritized(parser.NewSetextHeadingParser(), 100),
			util.Prioritized(parser.NewThematicBreakParser(), 200),
			util.Prioritized(parser.NewListParser(), 300),
			util.Prioritized(parser.NewListItemParser(), 400),
			util.Prioritized(parser.NewCodeBlockParser(), 500),
			util.Prioritized(parser.NewATXHeadingParser(), 600),
			util.Prioritized(parser.NewFencedCodeBlockParser(), 700),
			util.Prioritized(parser.NewBlockquoteParser(), 800),
			util.Prioritized(parser.NewHTMLBlockParser(), 900),
			util.Prioritized(parser.NewParagraphParser(), 1000),
		),
		parser.WithParagraphTransformers(util.Prioritized(parser.LinkReferenceParagraphTransformer, 100)),
	)
	r := html.New(html.WithXHTML(), html.WithUnsafe())
	var out []blockCase
	for _, c := range cases {
		var buf bytes.Buffer
		src := []byte(c.Markdown)
		if err := r.Render(&buf, src, p.Parse(src)); err != nil {
			panic(err)
		}
		out = append(out, blockCase{c.Example, buf.String()})
	}
	var js bytes.Buffer
	enc := json.NewEncoder(&js)
	enc.SetEscapeHTML(false)
	enc.SetIndent("", "  ")
	if err := enc.Encode(out); err != nil {
		panic(err)
	}
	if err := os.WriteFile("../../testdata/spec-blocks.json", js.Bytes(), 0o644); err != nil {
		panic(err)
	}
}
