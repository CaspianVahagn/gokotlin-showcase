# Acceptance data set

679 runs of a One Billion Row Challenge program with the interface of go-1brc: `-revision=1..10`, `-goroutines`,
`-benchall`, `-cpuprofile` and an input file. Every expected result was recorded from go-1brc. All inputs were generated
for this set with a fixed seed.

## What is covered

- `cases/measurements/`: ordinary files with 20 to 413 stations.
- `cases/edges/`: one line, one station, negative, zero, -0.0 and rounding, 99.9 and -99.9, names of 1 to 100 bytes,
  non-ASCII and non-UTF-8 names, 10000 stations, files smaller than the number of goroutines, empty file, CRLF, missing
  final newline, blank lines.
- `cases/block-boundary/`: lines that cross the 1 MiB read block.
- `cases/number-forms/` and `cases/bad-input/`: what `strconv.ParseFloat` accepts and rejects (revisions 1, 2 and 8).
- `cases/command-line/`: flags, usage, errors and exit status, `-benchall`, CPU profile.

A directory with `runs` lists pairs of revision and goroutines (`-` is the default). A directory with `args` holds one
command line. A pair is listed only where go-1brc itself answers correctly: some revisions of go-1brc drop or garble
lines without a final newline, with CRLF, with lines that have no `;`, or (revision 10) near the end of a part. Revision 8
can round an exact half differently from run to run. Those combinations are not part of the set.

## How to run

    ./run.sh path/to/program            # all cases, exit status 1 on any failure
    ./record.sh path/to/go-1brc         # record the expected results again
    (cd tool && go run . path/to/go-1brc ../cases)   # write the inputs and run lists again (use an empty cases directory)

Needs bash, sed, cmp, gzip and timeout.

## What is normalised

The program name in the usage line, run times and speed ratios, and the temporary directory.

## Known differences

None.
