// Command fairloc finds the lines of a Go module that a workload used, for a line count of two programs that share only some
// features (scripts/loc-fair.sh). It reads a coverage profile and writes one mark per code line:
//
//	A  the line ran, or a line that ran uses this declaration
//	B  the line did not run, but its function did (error paths, options the workload does not set)
//	-  not used
//
// Statements, branches, functions and declarations whose names contain a word of -foreign (features only one of the programs
// has) are "-" even when they ran, and so are the fields of monitor.go whose JSON name is not in -tags.
package main

import (
	"bufio"
	"flag"
	"fmt"
	"go/ast"
	"go/token"
	"go/types"
	"os"
	"path/filepath"
	"reflect"
	"sort"
	"strconv"
	"strings"
	"unicode"

	"golang.org/x/tools/go/packages"
)

type blk struct{ sl, sc, el, ec, n int }

var foreign = map[string]bool{}
var tags = map[string]bool{}
var fset *token.FileSet
var monFields = map[types.Object]bool{}

func words(s string) []string {
	var out []string
	var cur []rune
	rs := []rune(s)
	for i, r := range rs {
		if !unicode.IsLetter(r) && !unicode.IsDigit(r) {
			if len(cur) > 0 {
				out = append(out, strings.ToLower(string(cur)))
				cur = nil
			}
			continue
		}
		if len(cur) > 0 && unicode.IsUpper(r) && (unicode.IsLower(rs[i-1]) || (i+1 < len(rs) && unicode.IsLower(rs[i+1]))) {
			out = append(out, strings.ToLower(string(cur)))
			cur = nil
		}
		cur = append(cur, r)
	}
	if len(cur) > 0 {
		out = append(out, strings.ToLower(string(cur)))
	}
	return out
}
func fname(s string) bool {
	for _, w := range words(s) {
		if foreign[w] {
			return true
		}
	}
	return false
}

type file struct {
	path, short string
	code        map[int]bool
	blocks      []blk
	A, B        map[int]bool
	dA, dB      map[int]bool
}

func codeLines(p string) map[int]bool {
	f, _ := os.Open(p)
	defer f.Close()
	sc := bufio.NewScanner(f)
	sc.Buffer(nil, 1<<22)
	m := map[int]bool{}
	in := false
	for n := 1; sc.Scan(); n++ {
		t := strings.TrimSpace(sc.Text())
		if t == "" || strings.HasPrefix(t, "//") {
			continue
		}
		if strings.HasPrefix(t, "/*") {
			in = true
		}
		if in {
			if strings.Contains(t, "*/") {
				in = false
			}
			continue
		}
		m[n] = true
	}
	return m
}
func ln(p token.Pos) int { return fset.Position(p).Line }

func main() {
	dir := flag.String("dir", "", "")
	cov := flag.String("cov", "", "")
	mod := flag.String("mod", "", "")
	fw := flag.String("foreign", "", "")
	tg := flag.String("tags", "", "")
	dump := flag.String("dump", "", "")
	flag.Parse()
	for _, w := range strings.Split(*fw, ",") {
		if w != "" {
			foreign[w] = true
		}
	}
	for _, w := range strings.Split(*tg, ",") {
		if w != "" {
			tags[w] = true
		}
	}
	fset = token.NewFileSet()
	cfg := &packages.Config{Mode: packages.LoadSyntax, Dir: *dir, Fset: fset, Env: append(os.Environ(), "GOWORK=off", "CGO_ENABLED=0")}
	pkgs, err := packages.Load(cfg, flag.Args()...)
	if err != nil {
		panic(err)
	}
	cb := map[string]map[blk]int{}
	cf, _ := os.Open(*cov)
	sc := bufio.NewScanner(cf)
	for sc.Scan() {
		l := sc.Text()
		i := strings.LastIndex(l, ":")
		if strings.HasPrefix(l, "mode:") {
			continue
		}
		var b blk
		var st int
		fmt.Sscanf(l[i+1:], "%d.%d,%d.%d %d %d", &b.sl, &b.sc, &b.el, &b.ec, &st, &b.n)
		n := b.n
		b.n = 0
		if cb[l[:i]] == nil {
			cb[l[:i]] = map[blk]int{}
		}
		cb[l[:i]][b] += n
	}
	files := map[string]*file{}
	infoOf := map[string]*types.Info{}
	astOf := map[string]*ast.File{}
	for _, p := range pkgs {
		if len(p.Errors) > 0 {
			fmt.Fprintln(os.Stderr, p.Errors[0])
		}
		for _, a := range p.Syntax {
			path := fset.Position(a.Pos()).Filename
			rel, _ := filepath.Rel(*dir, path)
			f := &file{path: path, short: rel, code: codeLines(path), A: map[int]bool{}, B: map[int]bool{}, dA: map[int]bool{}, dB: map[int]bool{}}
			for b, n := range cb[*mod+"/"+rel] {
				b.n = n
				f.blocks = append(f.blocks, b)
			}
			files[path] = f
			infoOf[path] = p.TypesInfo
			astOf[path] = a
			if strings.HasSuffix(path, "/monitor.go") && len(tags) > 0 {
				ast.Inspect(a, func(n ast.Node) bool {
					if s, ok := n.(*ast.StructType); ok {
						for _, fl := range s.Fields.List {
							if fl.Tag == nil {
								continue
							}
							t, _ := strconv.Unquote(fl.Tag.Value)
							j := strings.Split(reflect.StructTag(t).Get("json"), ",")[0]
							if j != "" && !tags[j] {
								for _, nm := range fl.Names {
									monFields[p.TypesInfo.Defs[nm]] = true
								}
							}
						}
					}
					return true
				})
			}
		}
	}
	type tot struct{ a, b, da, db int }
	for path, a := range astOf {
		f, info := files[path], infoOf[path]
		isF := func(id *ast.Ident) bool { return fname(id.Name) || monFields[info.Uses[id]] }
		hasF := func(n ast.Node) bool {
			if n == nil || reflect.ValueOf(n).IsNil() {
				return false
			}
			r := false
			ast.Inspect(n, func(x ast.Node) bool {
				if _, ok := x.(*ast.FuncLit); ok {
					return false
				}
				if id, ok := x.(*ast.Ident); ok && isF(id) {
					r = true
				}
				return !r
			})
			return r
		}
		executed := func(n ast.Node) bool {
			s, e := fset.Position(n.Pos()), fset.Position(n.End())
			any := false
			for _, b := range f.blocks {
				in := (b.sl > s.Line || b.sl == s.Line && b.sc >= s.Column) && (b.sl < e.Line || b.sl == e.Line && b.sc <= e.Column)
				if in {
					any = true
					if b.n > 0 {
						return true
					}
				}
			}
			return !any
		}
		for _, d := range a.Decls {
			fd, ok := d.(*ast.FuncDecl)
			if !ok || fd.Body == nil || len(f.blocks) == 0 || !executed(fd.Body) {
				continue
			}
			hit := false
			for _, b := range f.blocks {
				if b.n > 0 && b.sl >= ln(fd.Pos()) && b.el <= ln(fd.End()) {
					hit = true
				}
			}
			if !hit || fname(fd.Name.Name) {
				continue
			}
			if fd.Recv != nil && hasF(fd.Recv.List[0].Type) {
				continue
			}
			for l := ln(fd.Pos()); l <= ln(fd.End()); l++ {
				if f.code[l] {
					f.A[l] = true
					f.B[l] = true
				}
			}
			rm := func(m map[int]bool, x, y int) {
				for l := x; l <= y; l++ {
					delete(m, l)
				}
			}
			both := func(x, y int) { rm(f.A, x, y); rm(f.B, x, y) }
			ast.Inspect(fd.Body, func(n ast.Node) bool {
				switch s := n.(type) {
				case *ast.IfStmt:
					ex := executed(s.Body)
					fr := hasF(s.Cond) || hasF(s.Init)
					end := ln(s.Body.End())
					if s.Else != nil {
						if _, ok := s.Else.(*ast.IfStmt); ok {
							end--
						}
					}
					if s.Else != nil {
						if e, ok := s.Else.(*ast.BlockStmt); ok && !executed(e) {
							rm(f.A, ln(e.Pos())+1, ln(e.End())-1)
							if !ex {
								rm(f.A, ln(s.Pos()), ln(e.End()))
							}
						}
					}
					if fr {
						if ex {
							both(ln(s.Pos()), ln(s.Body.Lbrace))
							both(end, end)
						} else {
							both(ln(s.Pos()), end)
						}
					}
					if !ex {
						rm(f.A, ln(s.Pos()), end)
					}
				case *ast.CaseClause:
					fr := len(s.List) > 0
					for _, e := range s.List {
						if !hasF(e) {
							fr = false
						}
					}
					ex := len(s.Body) == 0 || caseExec(f, s.Colon, s.End())
					if fr {
						if ex {
							both(ln(s.Pos()), ln(s.Colon))
						} else {
							both(ln(s.Pos()), ln(s.End()))
						}
					}
					if !ex {
						rm(f.A, ln(s.Pos()), ln(s.End()))
					}
				case *ast.CommClause:
					if len(s.Body) > 0 && !caseExec(f, s.Colon, s.End()) {
						rm(f.A, ln(s.Pos()), ln(s.End()))
					}
				case *ast.ForStmt:
					if !executed(s.Body) {
						rm(f.A, ln(s.Pos()), ln(s.End()))
						if hasF(s.Cond) || hasF(s.Init) {
							both(ln(s.Pos()), ln(s.End()))
						}
					}
				case *ast.RangeStmt:
					if !executed(s.Body) {
						rm(f.A, ln(s.Pos()), ln(s.End()))
						if hasF(s.X) {
							both(ln(s.Pos()), ln(s.End()))
						}
					}
				case *ast.ExprStmt, *ast.AssignStmt, *ast.ReturnStmt, *ast.DeclStmt, *ast.DeferStmt, *ast.GoStmt, *ast.IncDecStmt, *ast.SendStmt:
					lit := false
					ast.Inspect(n, func(x ast.Node) bool {
						switch x.(type) {
						case *ast.FuncLit, *ast.CompositeLit:
							lit = true
						}
						return true
					})
					if hasF(n) && !lit {
						both(ln(n.Pos()), ln(n.End()))
					}
					if hasF(n) && lit {
						ast.Inspect(n, func(x ast.Node) bool {
							if _, ok := x.(*ast.FuncLit); ok {
								return false
							}
							if id, ok := x.(*ast.Ident); ok && isF(id) {
								both(ln(id.Pos()), ln(id.Pos()))
							}
							return true
						})
					}
				}
				return true
			})
			// lines that only a block that never ran covers
			cv := map[int]int{}
			for _, b := range f.blocks {
				if b.sl < ln(fd.Pos()) || b.el > ln(fd.End()) {
					continue
				}
				for l := b.sl; l <= b.el; l++ {
					if b.n > 0 {
						cv[l] = 1
					} else if cv[l] == 0 {
						cv[l] = -1
					}
				}
			}
			for l, c := range cv {
				if c < 0 {
					delete(f.A, l)
				}
			}
		}
	}
	// declarations the kept lines use, to a fixpoint
	type dl struct {
		f     *file
		lines []int
		node  ast.Node
		info  *types.Info
	}
	decl := map[types.Object]dl{}
	for path, a := range astOf {
		f, info := files[path], infoOf[path]
		add := func(id *ast.Ident, n ast.Node, ls ...int) {
			if o := info.Defs[id]; o != nil && !fname(id.Name) && !monFields[o] {
				decl[o] = dl{f, ls, n, info}
			}
		}
		span := func(n ast.Node) []int {
			var r []int
			for l := ln(n.Pos()); l <= ln(n.End()); l++ {
				r = append(r, l)
			}
			return r
		}
		for _, d := range a.Decls {
			g, ok := d.(*ast.GenDecl)
			if !ok {
				continue
			}
			for _, sp := range g.Specs {
				switch s := sp.(type) {
				case *ast.ValueSpec:
					for _, id := range s.Names {
						add(id, s, span(s)...)
					}
				case *ast.TypeSpec:
					switch t := s.Type.(type) {
					case *ast.StructType:
						add(s.Name, s.Name, ln(s.Pos()), ln(s.End()))
						for _, fl := range t.Fields.List {
							for _, id := range fl.Names {
								add(id, fl.Type, span(fl)...)
							}
						}
					case *ast.InterfaceType:
						add(s.Name, s.Name, ln(s.Pos()), ln(s.End()))
						for _, fl := range t.Methods.List {
							for _, id := range fl.Names {
								add(id, fl.Type, span(fl)...)
							}
						}
					default:
						add(s.Name, s.Type, span(s)...)
					}
				}
			}
		}
	}
	for pass := 0; pass < 2; pass++ {
		seen := map[types.Object]bool{}
		var q []types.Object
		push := func(o types.Object) {
			if v, ok := o.(*types.Var); ok {
				o = v.Origin()
			}
			if _, ok := decl[o]; ok && !seen[o] {
				seen[o] = true
				q = append(q, o)
			}
		}
		for path, a := range astOf {
			f, info := files[path], infoOf[path]
			keep := f.A
			if pass == 1 {
				keep = f.B
			}
			if len(keep) == 0 {
				continue
			}
			ast.Inspect(a, func(n ast.Node) bool {
				if id, ok := n.(*ast.Ident); ok && keep[ln(id.Pos())] {
					if o := info.Uses[id]; o != nil {
						push(o)
					}
				}
				return true
			})
		}
		for len(q) > 0 {
			o := q[0]
			q = q[1:]
			d := decl[o]
			m := d.f.dA
			if pass == 1 {
				m = d.f.dB
			}
			for _, l := range d.lines {
				if d.f.code[l] {
					m[l] = true
				}
			}
			ast.Inspect(d.node, func(n ast.Node) bool {
				if id, ok := n.(*ast.Ident); ok {
					if u := d.info.Uses[id]; u != nil {
						push(u)
					}
				}
				return true
			})
		}
	}
	var ps []string
	for p := range files {
		ps = append(ps, p)
	}
	sort.Strings(ps)
	var T tot
	w, _ := os.Create(*dump)
	defer w.Close()
	fmt.Printf("%-34s %6s | %6s %6s | %6s %6s\n", "file", "all", "A code", "A decl", "B code", "B decl")
	for _, p := range ps {
		f := files[p]
		if len(f.A)+len(f.B)+len(f.dB) == 0 {
			continue
		}
		fmt.Printf("%-34s %6d | %6d %6d | %6d %6d\n", f.short, len(f.code), len(f.A), len(f.dA), len(f.B), len(f.dB))
		T.a += len(f.A)
		T.da += len(f.dA)
		T.b += len(f.B)
		T.db += len(f.dB)
		for l := range f.code {
			s := "-"
			if f.B[l] || f.dB[l] {
				s = "B"
			}
			if f.A[l] || f.dA[l] {
				s = "A"
			}
			fmt.Fprintf(w, "%s:%d %s\n", f.short, l, s)
		}
	}
	fmt.Printf("%-34s %6s | %6d %6d | %6d %6d\n", "sum", "", T.a, T.da, T.b, T.db)
}

func caseExec(f *file, colon, end token.Pos) bool {
	s, e := fset.Position(colon), fset.Position(end)
	any := false
	for _, b := range f.blocks {
		if (b.sl > s.Line || b.sl == s.Line && b.sc >= s.Column) && (b.sl < e.Line || b.sl == e.Line && b.sc < e.Column) {
			any = true
			if b.n > 0 {
				return true
			}
		}
	}
	return !any
}
