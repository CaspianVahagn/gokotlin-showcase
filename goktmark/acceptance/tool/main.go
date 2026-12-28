// Command tool writes this data set's own documents (fixed seed) and the manifest of all runs. The inputs under
// cases/upstream are not written here: they are the examples of the CommonMark spec and of goldmark's test files.
//
//	go run . <cases dir>
package main

import (
	"fmt"
	"io/fs"
	"math/rand/v2"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
)

const all = "-unsafe -xhtml -hardwraps -gfm -footnote -deflist -typographer -autoheadingid -attribute"

// The flags that mirror the configuration of goldmark's own test of each group.
var upstreamFlags = map[string]string{
	"spec":                           "-xhtml -unsafe",
	"extra":                          "-xhtml -unsafe",
	"options-auto-heading-id":        "-attribute -autoheadingid",
	"options-parse-delimiter-simple": "-unsafe",
	"ext-definition_list":            "-unsafe -deflist",
	"ext-footnote":                   "-unsafe -footnote",
	"ext-linkify":                    "-unsafe -gfm",
	"ext-strikethrough":              "-unsafe -gfm",
	"ext-table":                      "-unsafe -xhtml -gfm",
	"ext-tasklist":                   "-unsafe -gfm",
	"ext-typographer":                "-unsafe -typographer",
}

type run struct {
	expected, input, flags string
}

var (
	casesDir string
	runs     []run
	rng      = rand.New(rand.NewPCG(20260701, 2))
)

// doc writes one document; it runs without flags, with every flag, and with each of the given flag sets.
func doc(group, name, text string, flagSets ...string) {
	path := filepath.Join(group, name+".md")
	check(os.MkdirAll(filepath.Join(casesDir, group), 0o755))
	check(os.WriteFile(filepath.Join(casesDir, path), []byte(text), 0o644))
	sets := []string{"", all}
	for _, f := range flagSets {
		if !slices.Contains(sets, f) {
			sets = append(sets, f)
		}
	}
	for i, f := range sets {
		runs = append(runs, run{filepath.Join(group, name+"."+strconv.Itoa(i)+".out"), path, f})
	}
}

// command is a run with its own arguments; input "" means no file argument, stdin is used when flags end with "<" input.
func command(name, input, flags string) {
	runs = append(runs, run{filepath.Join("command-line", name+".out"), input, flags})
}

const readme = `# Tide Table

![build](https://img.example.org/build.svg) [![docs](https://img.example.org/docs.svg "Documentation")](https://docs.example.org)

A small command line program that prints **tide tables** for a harbour. It is _fast_, needs no network and
keeps its data in one file.

## Contents

- [Install](#install)
- [Usage](#usage)
  - [Options](#options)
- [Licence](#licence)

## Install

` + "```bash" + `
curl -sSL https://example.org/install.sh | sh   # or build it yourself
make && sudo make install
` + "```" + `

## Usage

Run ` + "`tides --port Husum`" + ` to print today's table:

    TIME   HEIGHT
    04:12  3.41 m
    10:47  0.52 m

### Options

| Option      | Default | Meaning                          |
|:------------|:-------:|---------------------------------:|
| ` + "`--port`" + `    |  none   | name of the harbour              |
| ` + "`--days`" + `    |    1    | number of days, at most 31       |
| ` + "`--unit`" + `    |   m     | ` + "`m` \\| `ft`" + `                        |

> **Note**
> Heights are *predictions*. Wind can change them by more than a metre.
>
> 1. Check the forecast.
> 2. Ask a local.

- [x] offline mode
- [ ] graphical output
- [ ] ~~teletext~~

See www.example.org, https://example.org/a_(b)?q=1&r=2 or write to <harbour@example.org>.

Licence
-------

MIT[^1]. "Fair winds" -- the authors... 'til next time.

[^1]: See the file LICENSE.

Harbour
: A sheltered place for ships.
: Also a verb.

<details><summary>Changelog</summary>
<p>0.2: faster.</p>
</details>
`

func documents() {
	doc("documents", "readme", readme, "-gfm", "-gfm -autoheadingid", "-footnote -deflist", "-unsafe")

	doc("documents", "nested-lists-and-quotes", `1. one
   - two
     > three
     > * four
     >   1) five
     >      `+"```"+`
     >      code in the depth
     >      `+"```"+`
   - six

     with a second paragraph
2. seven
10. eight

> > > deep
> > lazy continuation
> back
- loose

- list

* tight
+ other list

0. starts at zero
123456789. big start
1234567890. not a list
- 
  empty item
-
- # heading in item
- ---
- [ref]: /in-item
[ref]
`, "-gfm")

	doc("documents", "tables", `| a | b | c | d |
|---|:--|--:|:-:|
| 1 | 2 | 3 | 4 |
| short |
| too | many | cells | here | extra |
| `+"`x\\|y`"+` | a\|b | **bold** | <b>raw</b> |

a | b
-:|:-
[l](/u) | ![i](/s "t")

> | quoted | table |
> |---|---|
> | x | y |

- item

  | in | list |
  |----|------|
  |    |      |

|only header|
|---|

| mismatch | header |
|---|
| not a table |

paragraph directly above
| h |
| - |
| v |
text directly below

| 名前 | 値 |
|------|----|
| 😀 | ½ |
`, "-gfm", "-gfm -xhtml", "-gfm -unsafe")

	doc("documents", "task-lists", `- [ ] open
- [x] done
- [X] done too
- [  ] two spaces
- [] none
- [x]no space
- [ ]
1. [x] ordered
   - [ ] nested
> - [x] quoted
[x] not in a list
- text [x] in the middle
`, "-gfm", "-gfm -xhtml")

	doc("documents", "footnotes", `A[^1] B[^two] C[^1] D[^missing] E[^Two] F[^ spaced] G[^long note].

[^two]: Second, defined first, with a nested[^three] one.

[^1]: First.

    With a second paragraph.

    - and a list

[^three]: Third refers back[^two].
[^unused]: Never referenced.
[^1]: Duplicate definition.
[^empty]:
[^long note]: spaces in the label.

> quoted[^q]
>
> [^q]: inside a quote.

| t[^1] |
|---|

# Heading[^1]
`, "-footnote", "-footnote -gfm")

	doc("documents", "definition-lists", `Term
: Definition

Term two
Term three

: Loose definition

  with two paragraphs

: > quoted
: - list

Code term `+"`x`"+`
:    indented code?

: no term

Term
~ tilde is not a marker

> Quoted term
> : quoted definition
`, "-deflist", "-deflist -xhtml")

	doc("documents", "typographer", `"Double" and 'single' quotes, "nested 'inside' double".
Apostrophes: it's, don't, the '90s, rock 'n' roll, James' book, O'Neill.
Dashes -- and --- and ---- and -, ranges 1--2.
Ellipsis... and .... and ..
Angle <<quoted>> and << spaced >>.
6'2" tall, 5" disc.
"Unclosed quote, and one closed" here'.
“already curly” «guillemets»
日本"引用"語 and é'é.
"**bold inside**" and **"quote inside"** and *'x'*.
`+"`\"code\" -- ...`"+` stays.
["link"](/a "title -- with ...")
<span title="a -- b">"raw"</span>
'
"
`, "-typographer", "-typographer -unsafe")

	doc("documents", "raw-html-and-dangerous-links", `<div onclick="alert(1)">
*not emphasis inside a block*
</div>

<script>
document.write("<h1>x</h1>")
</script>

Inline <span style="x">html</span> and <!-- comment --> and <![CDATA[x]]> and <?php echo 1 ?> and <!DOCTYPE html>.

[js](javascript:alert(1))
[JS](JavaScript:alert(1))
[vb](vbscript:x)
[file](file:///etc/passwd)
[data](data:text/html;base64,PHNjcmlwdD4=)
[png](data:image/png;base64,iVBOR)
[gif](data:image/gif;base64,R0lG)
[svg](data:image/svg+xml;base64,PHN2Zz4=)
[entity](&#106;avascript:alert(1))
[hex](&#x6A;avascript:alert(1))
[percent](%6Aavascript:alert(1))
[space]( javascript:alert(1) )
[tab](java	script:alert(1))
![img](javascript:alert(1))
<javascript:alert(1)>
<DATA:text/html,x>
[ref][bad]
[quote](/a"b'c<d>e)
[title](/u "\"<script>\"")
![alt <b>*em*</b>](/i.png)

[bad]: javascript:void(0)

<a href="javascript:x">raw</a>
<textarea>
_kept_
</textarea>
<pre>
  pre  &amp;
</pre>
`, "-unsafe", "-gfm", "-gfm -unsafe")

	doc("documents", "heading-ids", `# Title
# Title
# Title
## Title-1
# title
# Zürich und Ångström
# 日本語の見出し
# 😀 Party 🎉
# !!!
# ???
#
## 
# 123
#   spaced   out   
# `+"`code`"+` and [link](/x) and *em*
# Explicit {#my-id .cls data-x="1"}
# Explicit again {#my-id}
# my id
Setext {#set .a .b}
===
Multi line
setext heading
---
> # Quoted heading
- # Listed heading
# heading
# Über-uns_2.0 (neu)
# trailing hashes ##
# not closing\#
`, "-autoheadingid", "-attribute", "-autoheadingid -attribute")

	doc("documents", "attributes", `# H {#a .b .c key=val key2="v 2" key3='v3' n=1 b=true f=1.5 arr=[1,2,"x"] o={k=v}}
## H {bad}
## H {#x} trailing
## H {class="one two" .three}
## H { #spaced  .x }
## H {onclick="alert(1)" style="a:b"}
## H {#"}
## H {}
Setext {.s}
---
paragraph {.p}

`+"```go {.code}"+`
x := 1
`+"```"+`
`, "-attribute", "-attribute -autoheadingid")

	doc("documents", "link-references", `[a] [A] [b][a] [c][] [d] [e f] [E   F] [ß] [SS] [Σ] [σ] [dup] [nested [a]] [\]] [x][missing] [a][a][a]

[a]: /a "one"
[c]: <> 'empty destination'
[d]: <url with spaces> (paren title)
[e f]:
  /ef
  "title
  over lines"
[ß]: /sharp
[Σ]: /sigma
[dup]: /first
[dup]: /second
[\]]: /bracket
[bad]: /url "unclosed
[bad2]: /url "title" junk
> [q]: /quoted

[q] [bad] [bad2]

[used before](/x) [full][a] ![img][a] ![a] [*emph*][a] [`+"`code]`"+`](/c)
[link [in [deep]] text](/u)
[a](<b)c>) [a](b\)c) [a](b(c)d) [a](b(c) [a](url "t" x) [a] (space)
[long label `+strings.Repeat("x", 1005)+`]: /toolong
[long label `+strings.Repeat("x", 1005)+`]
`, "-gfm")

	doc("documents", "linkify", `www.example.com www.example.com/a/b. (www.example.com) www.example.com) 
http://example.com/?q=a&amp; https://exa_mple.com https://a.b_c.d http://localhost:8080/x
ftp://files.example.org/pub foo@bar.example.com a.b-c_d@e.org a@b mailto:x@y.zz xmpp:a@b.cd/e
http://日本.jp/パス https://example.com/a(b)c(d) "http://quoted.example.com" *http://em.example.com*
~http://strike.example.com~ <http://angle.example.com> [http://in.link](/x) `+"`http://in.code`"+`
www.a.b!? http:// www. @ a@.com
`, "-gfm", "-gfm -typographer")

	doc("documents", "strikethrough-and-emphasis", `~one~ ~~two~~ ~~~three~~~ ~~a ~b~ c~~ ~~unclosed
a**b**c a__b__c *a **b** c* ***all*** **a*b**c* _a_b_ *$*alpha. *£*bravo. *€*charlie.
foo*"bar"* a * b * *a  *a**b* **a**b** 5*6*7 __init__ snake_case_name
*emph
over lines* **strong `+"`code*`"+` still**
`, "-gfm")

	doc("documents", "cjk-and-emoji", `日本語の文章は
改行しても空白を入れません。
中文**加粗**文本，中文*斜体*。**「括弧」**の後
한국어 텍스트
👨‍👩‍👧‍👦 *👍🏽* 🏳️‍🌈
ｆｕｌｌｗｉｄｔｈ　space
[リンク](/パス?q=値 "タイトル")
![画像](/a b.png)
<http://例え.テスト/ü>
[u](/a%20b%zz%2)
`, "-gfm", "-hardwraps")

	doc("documents", "entities-and-escapes", `&amp; &lt; &copy; &nbsp; &#35; &#X22; &#0; &#1234567; &#xD800; &#x110000; &bogus; &amp &MadeUpEntity; &ngE;
\! \" \# \$ \% \& \' \( \) \* \+ \, \- \. \/ \: \; \< \= \> \? \@ \[ \\ \] \^ \_ \{ \| \} \~ \a \
hard\
break two spaces  
end < > & " '
`+"``` a&amp;b\\*c d\n<&>\n```"+`
~~~~ x
~~~
~~~~
[a&b](/c&d?e=&lt; "&quot;")
`, "-xhtml")
}

func hostile() {
	doc("hostile", "empty", "")
	doc("hostile", "only-newline", "\n")
	doc("hostile", "only-whitespace", "   \t \n \t\n\n    \n")
	doc("hostile", "no-final-newline", "# head\n\n- a\n- b\n\n```\nopen")
	doc("hostile", "tabs", "\tcode\n\t\tmore\n-\titem\n\n\tin item\n>\t\tquoted code\n1.\t\tx\n \t- y\n#\theading\n```\n\ttab\tin fence\n```\n*\t*\t*\n", "-gfm")
	doc("hostile", "crlf", strings.ReplaceAll(readme, "\n", "\r\n"), "-gfm", "-footnote -deflist", "-unsafe")
	doc("hostile", "cr-only", strings.ReplaceAll("# a\n\n- b\n- c\n\npara\ntwo  \nthree\n\n```\ncode\n```\n", "\n", "\r"), "-gfm")
	doc("hostile", "mixed-line-ends", "a\r\nb\rc\nd\n\r\n| x |\r\n|---|\n| y |\r\n", "-gfm")
	doc("hostile", "nul-bytes", "# a\x00b\n\n*\x00*\n\n[\x00](\x00 \"\x00\")\n\n```\x00\n\x00\n```\n<a\x00b>\n\x00\n", "-unsafe", "-gfm -unsafe")
	doc("hostile", "invalid-utf8", "# \xff\xfe\n\n*\x80*a\xc3 [\xed\xa0\x80](/\xc0\xaf \"\xf8\")\n\n`\xff`\n\n<http://\xff.example>\nwww.\xff.com\n\n| \xc3 |\n|---|\n\nTerm\xff\n: \xfe\n\n\"\xff\" -- \xe2\x80\n", "-unsafe", "-gfm -typographer", "-autoheadingid")
	doc("hostile", "invalid-utf8-linkify", "www.a\xff and http://b\xff and c@d.e\xff and <http://f\xff>\n", "-gfm")
	doc("hostile", "invalid-utf8-everywhere", "```i\xff x\n\xff\n```\n\n# h\xff {#i\xff .c\xff k=\"v\xff\"}\n\n[l\xff](/d\xff?q=\xff \"t\xff\") ![a\xff](/s\xff)\n\n[r\xff]\n\n[r\xff]: <u\xff> 't\xff'\n\nx[^f\xff]\n\n[^f\xff]: n\xff\n\n<t\xff> <x@y\xff.z> &am\xff; &#\xff; \\\xff\n\n- [x] \xff\n\n~~\xff~~ '\xff' \"\xff\"...\n\n<div\xff>\n\n<a b=\"\xff\">\n", "-gfm -footnote", "-attribute -autoheadingid", "-unsafe", "-unsafe -gfm -typographer")
	doc("hostile", "byte-order-mark", "\xef\xbb\xbf# heading\n\ntext\n", "-autoheadingid")
	doc("hostile", "control-characters", "a\x01b\x07c\x0bd\x0ce\x1bf\x7fg\n\n-\x0c item\n#\x0b h\n", "-gfm")

	words := []string{"alpha", "*beta*", "`gamma`", "[delta](/d)", "epsilon,", "\"zeta\"", "http://eta.example", "theta -- iota..."}
	var long strings.Builder
	for long.Len() < 150_000 {
		long.WriteString(words[rng.IntN(len(words))])
		long.WriteByte(' ')
	}
	doc("hostile", "very-long-line", long.String()+"\n", "-gfm -typographer")
	doc("hostile", "very-long-word", strings.Repeat("a", 200_000)+"\n# "+strings.Repeat("b", 20_000)+"\n", "-gfm", "-autoheadingid")
	doc("hostile", "very-long-url", "[x](/"+strings.Repeat("a%20", 10_000)+") <http://e.example/"+strings.Repeat("y", 30_000)+">\n", "-gfm")

	doc("hostile", "deep-brackets", strings.Repeat("[", 500)+"a"+strings.Repeat("]", 500)+"\n\n"+strings.Repeat("![", 200)+"a"+strings.Repeat("](/u)", 200)+"\n", "-gfm -footnote")
	doc("hostile", "open-brackets-only", strings.Repeat("[a](", 3_000)+"\n"+strings.Repeat("[", 5_000)+"\n", "-gfm")
	doc("hostile", "deep-emphasis", strings.Repeat("*", 1_000)+"a"+strings.Repeat("*", 1_000)+"\n\n"+strings.Repeat("*a _b ", 500)+strings.Repeat("c_ d* ", 500)+"\n", "-gfm")
	doc("hostile", "unclosed-delimiters", strings.Repeat("*a **b _c __d ~~e ", 1_000)+"\n"+strings.Repeat("a` ", 2_000)+"\n"+strings.Repeat("<a ", 3_000)+"\n"+strings.Repeat("<!--", 1_000)+"\n", "-gfm -unsafe")
	doc("hostile", "backtick-runs", func() string {
		var b strings.Builder
		for i := 1; i < 120; i++ {
			b.WriteString("e" + strings.Repeat("`", i))
		}
		return b.String() + "\n"
	}())
	doc("hostile", "deep-quotes", strings.Repeat(">", 300)+" x\n"+strings.Repeat("> ", 100)+"- y\n")
	doc("hostile", "deep-lists", func() string {
		var b strings.Builder
		for i := 0; i < 80; i++ {
			b.WriteString(strings.Repeat("  ", i) + "- level " + strconv.Itoa(i) + "\n")
		}
		return b.String()
	}(), "-gfm")
	doc("hostile", "many-references", func() string {
		var b strings.Builder
		for i := 0; i < 3_000; i++ {
			fmt.Fprintf(&b, "[r%d] ", i*7%3_000)
		}
		b.WriteString("\n\n")
		for i := 0; i < 3_000; i++ {
			fmt.Fprintf(&b, "[r%d]: /u/%d \"t%d\"\n", i, i, i)
		}
		return b.String()
	}())
	doc("hostile", "many-footnotes", func() string {
		var b strings.Builder
		for i := 0; i < 600; i++ {
			fmt.Fprintf(&b, "w[^n%d] ", i*11%600)
		}
		b.WriteString("\n\n")
		for i := 0; i < 600; i++ {
			fmt.Fprintf(&b, "[^n%d]: note %d\n\n", i, i)
		}
		return b.String()
	}(), "-footnote")
	doc("hostile", "wide-table", strings.Repeat("|h", 200)+"|\n"+strings.Repeat("|-", 200)+"|\n"+strings.Repeat(strings.Repeat("|c", 200)+"|\n", 100), "-gfm")
	doc("hostile", "large-document", strings.Repeat(readme+"\n", 250), "-gfm -footnote -autoheadingid")

	// Random mixtures of Markdown syntax, the same every time.
	atoms := []string{"*", "**", "_", "__", "~", "~~", "`", "```", "[", "]", "(", ")", "<", ">", "!", "#", "-", "+", "=", "|", ":", "\"", "'", ".", "\\", "&", ";", "{", "}", "^",
		" ", " ", " ", " ", "  ", "\t", "\n", "\n", "\n", "\n\n", "\r\n", "a", "b", "word", "1.", "10)", "- [x] ", "[^1]", "[^1]: ", "|---|", "http://", "www.", "@", "x.com", "é", "語", "😀", "\u00a0", "<div>", "</div>", "<!--", "-->", "<a href='", "javascript:", "data:", "{#i}", "&amp;", "&#1;", "...", "--", "\x00", "\xff"}
	for n := 0; n < 300; n++ {
		var b strings.Builder
		size := 5 + rng.IntN(400)
		for i := 0; i < size; i++ {
			b.WriteString(atoms[rng.IntN(len(atoms))])
		}
		doc("random", fmt.Sprintf("%03d", n), b.String(), []string{"-unsafe", "-gfm", "-gfm -footnote", "-deflist -typographer", "-attribute -autoheadingid", "-hardwraps -xhtml"}[n%6])
	}
}

func commandLine() {
	check(os.MkdirAll(filepath.Join(casesDir, "command-line"), 0o755))
	check(os.WriteFile(filepath.Join(casesDir, "command-line", "in.md"), []byte("# Hi \"there\"\n\n<b>x</b> ~~y~~\n"), 0o644))
	in := "command-line/in.md"
	command("stdin", "", "<"+in)
	command("stdin-with-flags", "", "-gfm -unsafe <"+in)
	command("stdin-empty", "", "<"+os.DevNull)
	command("double-dash-flags", in, "--gfm --xhtml")
	command("flag-equals-false", in, "-unsafe=false -gfm=true")
	command("flag-after-file", "", in+" -gfm")
	command("two-files", "", in+" "+in)
	command("missing-file", "", "no-such-file.md")
	command("directory-as-file", "", "command-line")
	command("unknown-flag", in, "-markdown")
	command("bad-boolean", in, "-unsafe=maybe")
	command("bad-bench", in, "-bench=many")
	command("help", "", "-h")
	command("bench-zero", in, "-bench 0")
	command("bench-negative", in, "-bench -5")
	command("bench", in, "-bench 3")
	command("bench-all-flags", in, all+" -bench 2")
}

func upstream() {
	root := filepath.Join(casesDir, "upstream")
	check(filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() || !strings.HasSuffix(path, ".md") {
			return err
		}
		rel, err := filepath.Rel(casesDir, path)
		if err != nil {
			return err
		}
		group := filepath.Base(filepath.Dir(path))
		flags, ok := upstreamFlags[group]
		if !ok {
			return fmt.Errorf("no flags for %s", group)
		}
		base := strings.TrimSuffix(rel, ".md")
		runs = append(runs, run{base + ".0.out", rel, flags}, run{base + ".1.out", rel, all})
		return nil
	}))
}

func check(err error) {
	if err != nil {
		panic(err)
	}
}

func main() {
	casesDir = os.Args[1]
	upstream()
	documents()
	hostile()
	commandLine()
	var manifest strings.Builder
	for _, r := range runs {
		input := r.input
		if input == "" {
			input = "-"
		}
		manifest.WriteString(r.expected + "\t" + input + "\t" + r.flags + "\n")
	}
	check(os.WriteFile(filepath.Join(casesDir, "manifest.tsv"), []byte(manifest.String()), 0o644))
	fmt.Println(len(runs), "cases")
}
