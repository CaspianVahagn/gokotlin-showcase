#!/usr/bin/env bash
# usage: run.sh <program>
# Runs every case of cases/manifest.tsv against <program> (same flags as goldmark's command line form) and compares standard
# output, standard error and the exit status with what was recorded from goldmark.
# record.sh calls this script with --record, which writes the expected files instead.
set -u
record=0
if [ "${1:-}" = --record ]; then record=1; shift; fi
[ $# -eq 1 ] || { echo "usage: $0 <program>" >&2; exit 2; }
program=$(command -v "$1") || { echo "no such program: $1" >&2; exit 2; }
program=$(cd "$(dirname "$program")" && pwd)/$(basename "$program")
cd "$(dirname "$0")/cases" 2>/dev/null || { echo "0/0 passed (no cases directory)"; exit 1; }
[ -s manifest.tsv ] || { echo "0/0 passed (no cases)"; exit 1; }
work=$(mktemp -d) || exit 2
trap 'rm -rf "$work"' EXIT

# Only for the command line cases: the program's own name and the measured numbers of -bench cannot be equal.
normalise() {
	sed -E -e 's#^Usage of .*:$#Usage of PROGRAM:#' -e 's#^usage: [^ ]+ \[flags\]#usage: PROGRAM [flags]#' \
		-e 's#^(bytes=[0-9]+ n=[0-9]+) ns/op=[0-9]+ MB/s=[0-9.]+ allocs/op=[0-9]+ B/op=[0-9]+$#\1 ns/op=N MB/s=N allocs/op=N B/op=N#' "$1"
}

total=0 passed=0
while IFS= read -r line; do
	expected=${line%%$'\t'*}
	rest=${line#*$'\t'}
	input=${rest%%$'\t'*}
	flags=${rest#*$'\t'}
	stdin=/dev/null
	if [[ $flags == *'<'* ]]; then
		stdin=${flags##*<}
		flags=${flags%%<*}
	fi
	read -r -a args <<<"$flags"
	[ "$input" = - ] || args+=("$input")
	total=$((total + 1))
	timeout 60 "$program" ${args[@]+"${args[@]}"} <"$stdin" >"$work/out" 2>"$work/err"
	status=$?
	if [[ $expected == command-line/* ]]; then
		normalise "$work/out" >"$work/n" && mv "$work/n" "$work/out"
		normalise "$work/err" >"$work/n" && mv "$work/n" "$work/err"
	fi
	: >"$work/status"
	if [ "$status" -ne 0 ] || [ -s "$work/err" ]; then
		{ echo "exit $status"; cat "$work/err"; } >"$work/status"
	fi
	errfile=${expected%.out}.err
	if [ "$record" = 1 ]; then
		if [ "$status" -ge 124 ]; then
			echo "FAIL $expected: the program did not finish normally (status $status)"
			continue
		fi
		cp "$work/out" "$expected"
		rm -f "$errfile"
		[ -s "$work/status" ] && cp "$work/status" "$errfile"
		passed=$((passed + 1))
		continue
	fi
	want=/dev/null
	[ -f "$errfile" ] && want=$errfile
	why=
	if [ ! -f "$expected" ]; then
		why="no expected file"
	elif ! cmp -s "$work/status" "$want"; then
		why="exit status or standard error differ (status $status: $(head -n 1 "$work/err" | cut -c1-120))"
	elif ! cmp -s "$work/out" "$expected"; then
		why="output differs"
	fi
	if [ -z "$why" ]; then
		passed=$((passed + 1))
	else
		echo "FAIL $expected [$input $flags]: $why"
	fi
done <manifest.tsv

if [ "$record" = 1 ]; then
	echo "$passed/$total recorded"
else
	echo "$passed/$total passed"
fi
[ "$total" -gt 0 ] && [ "$passed" -eq "$total" ]
