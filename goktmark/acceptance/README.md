# Acceptance data set

3004 runs of a Markdown to HTML command with the interface of goldmark: the flags `-unsafe -xhtml -hardwraps -gfm
-footnote -deflist -typographer -autoheadingid -attribute -bench` and a file or standard input. Every expected result was
recorded from goldmark v2.2.0.

## What is covered

- `cases/upstream/`: every example of the CommonMark spec and every case of goldmark's test files, each with the flags of
  its test and with all flags. Licences are in `licenses/`.
- `cases/documents/`: documents written for this set (a long README, nested blocks, tables, task lists, footnotes,
  definition lists, typographer, raw HTML and dangerous links, heading ids, attributes, link references, linkify, CJK).
- `cases/hostile/`: empty input, tabs, CR and CRLF, NUL, invalid UTF-8, very long lines, deep nesting, large documents.
- `cases/random/`: 300 random mixtures of Markdown syntax from a fixed seed.
- `cases/command-line/`: standard input, flag forms, errors and exit status, `-bench`.

`cases/manifest.tsv` lists each run: expected file, input and flags. An `.err` file beside an expected file holds the exit
status and standard error.

## How to run

    ./run.sh path/to/program                  # all cases, exit status 1 on any failure
    ./record.sh path/to/goldmark-command      # record the expected results again
    (cd tool && go run . ../cases)            # write the own documents and the manifest again

Needs bash, sed, cmp and timeout.

## What is normalised

The program name in usage messages, and the measured numbers of the `-bench` line.

## Known differences

None.
