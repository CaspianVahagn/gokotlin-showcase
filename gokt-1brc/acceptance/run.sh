#!/usr/bin/env bash
# usage: run.sh <program>
# Runs every case under cases/ against <program> (same flags and output as go-1brc) and compares the results with what was
# recorded from go-1brc. record.sh calls this script with --record, which writes the expected files instead.
#
# A case directory holds either `runs` (one "<revision> <goroutines>" per line, "-" for the default; each line is one case:
# the station table on standard output must be equal) or `args` (one argument per line; standard output, standard error and
# the exit status must be equal). {input} is the input file, {dir} a fresh temporary directory.
set -u
record=0
if [ "${1:-}" = --record ]; then record=1; shift; fi
[ $# -eq 1 ] || { echo "usage: $0 <program>" >&2; exit 2; }
program=$(command -v "$1") || { echo "no such program: $1" >&2; exit 2; }
program=$(cd "$(dirname "$program")" && pwd)/$(basename "$program")
cases=$(cd "$(dirname "$0")" && pwd)/cases
[ -d "$cases" ] || { echo "0/0 passed (no cases directory)"; exit 1; }
work=$(mktemp -d) || exit 2
trap 'rm -rf "$work"' EXIT

# What cannot be equal: the program's own name, run times and speed ratios, and the path of the temporary directory.
normalise() {
	sed -E -e "s#$work/dir#{dir}#g" \
		-e 's#^Usage: [^ ]+ #Usage: PROGRAM #' \
		-e 's#^(Processed [0-9.]+MB in ).*$#\1TIME#' \
		-e '/^r[0-9]+: /{s#[0-9][0-9.]*(ns|µs|ms|s)#TIME#g;s#\([0-9.]+x as#(RATIO as#}' "$1"
}

total=0 passed=0
fail() { echo "FAIL $1: $2"; }

invoke() { # out err arguments...
	local out=$1 err=$2
	shift 2
	timeout 120 "$program" "$@" </dev/null >"$out" 2>"$err"
}

while IFS= read -r dir; do
	name=${dir#"$cases"/}
	cd "$dir" || exit 2
	input=
	if [ -f input.txt ]; then
		input=input.txt
	elif [ -f input.txt.gz ]; then
		input=$work/input.txt
		gzip -dc input.txt.gz >"$input" || exit 2
	fi
	if [ -f runs ]; then
		[ "$record" = 1 ] && rm -f expected*.out
		recorded=" "
		while read -r rev goroutines; do
			total=$((total + 1))
			id="$name:r$rev:g$goroutines"
			args=("-revision=$rev")
			[ "$goroutines" = - ] || args+=("-goroutines=$goroutines")
			invoke "$work/out" "$work/err" "${args[@]}" "$input"
			status=$?
			normalise "$work/err" >"$work/nerr"
			if [ "$status" -ne 0 ]; then
				fail "$id" "exit status $status: $(head -n 1 "$work/err" | cut -c1-150)"
				continue
			fi
			if ! [[ $(cat "$work/nerr") =~ ^Processed\ [0-9.]+MB\ in\ TIME$ ]]; then
				fail "$id" "standard error: $(head -n 1 "$work/err" | cut -c1-150)"
				continue
			fi
			if [ "$record" = 1 ]; then
				want=expected.r$rev.out
				if [[ $recorded == *" $rev "* ]]; then
					[ -f "$want" ] || want=expected.out
					cmp -s "$work/out" "$want" || { fail "$id" "the output differs between two runs of one revision"; continue; }
				elif [ ! -f expected.out ]; then
					cp "$work/out" expected.out
				elif ! cmp -s "$work/out" expected.out; then
					cp "$work/out" "$want"
				fi
				recorded="$recorded$rev "
				passed=$((passed + 1))
				continue
			fi
			want=expected.r$rev.out
			[ -f "$want" ] || want=expected.out
			if [ -f "$want" ] && cmp -s "$work/out" "$want"; then
				passed=$((passed + 1))
			else
				fail "$id" "output differs from $want"
			fi
		done <runs
	elif [ -f args ]; then
		total=$((total + 1))
		rm -rf "$work/dir"
		mkdir -p "$work/dir"
		args=()
		profile=
		while IFS= read -r a; do
			[ -n "$a" ] || continue
			a=${a//\{input\}/$input}
			a=${a//\{dir\}/$work\/dir}
			[[ $a == -cpuprofile=* ]] && profile=${a#*=}
			args+=("$a")
		done <args
		invoke "$work/out" "$work/err" ${args[@]+"${args[@]}"}
		status=$?
		{ echo "exit $status"; normalise "$work/err"; } >"$work/nerr"
		if [ "$record" = 1 ]; then
			if [ "$status" -ge 124 ]; then
				fail "$name" "the program did not finish normally (status $status)"
				continue
			fi
			cp "$work/out" expected.out
			cp "$work/nerr" expected.err
			passed=$((passed + 1))
			continue
		fi
		why=
		if ! cmp -s "$work/nerr" expected.err; then
			why="exit status or standard error differ (status $status: $(head -n 1 "$work/err" | cut -c1-150))"
		elif ! cmp -s "$work/out" expected.out; then
			why="output differs"
		elif [ -n "$profile" ] && [ "$status" = 0 ] && ! gzip -t <"$profile" 2>/dev/null; then
			why="no CPU profile written"
		fi
		if [ -z "$why" ]; then passed=$((passed + 1)); else fail "$name" "$why"; fi
	fi
done < <(find "$cases" -mindepth 2 -maxdepth 2 -type d | LC_ALL=C sort)

if [ "$record" = 1 ]; then
	echo "$passed/$total recorded"
else
	echo "$passed/$total passed"
fi
[ "$total" -gt 0 ] && [ "$passed" -eq "$total" ]
