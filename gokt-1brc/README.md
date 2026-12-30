# gokt-1brc

The One Billion Row Challenge written in Kotlin® for gokt, a compiler that turns Kotlin® source code into Go: a revision by revision port of [benhoyt/go-1brc](https://github.com/benhoyt/go-1brc) (r1 to r10, MIT). It tries to show how close compiled Kotlin® gets to hand written Go on a hot loop, from the plain version to the tuned one.

## Run and test

Needs Go 1.26 or newer, JDK 25 and the compiler `gokt`.

```bash
mkdir -p data
go run ./tools/create-measurements -rows 100000000 -out data/m100m.txt     # 1.4 GB, 413 stations, seed 1
gokt build && go build -o build/gokt-1brc ./gen/cmd/gokt1brc
build/gokt-1brc -revision=10 data/m100m.txt      # flags as go-1brc: -revision, -goroutines, -benchall, -cpuprofile
scripts/bench.sh data/m100m.txt                    # every revision, original against port (idle machine)
gokt test
acceptance/run.sh build/gokt-1brc                # 679 runs against the recorded output of go-1brc
scripts/fetch-reference.sh                       # the Go original into reference/, to build and compare
```

The [acceptance data](acceptance/README.md) holds 679 runs recorded from go-1brc over all revisions: generated measurements, edge cases, block boundaries, number forms, bad input and the command line. The result is in [acceptance/RESULT.md](acceptance/RESULT.md).

| revision | idea |
|---|---|
| r1 | `bufio.Scanner`, `strconv.ParseFloat`, an immutable `data class` and `copy()` in a map |
| r2 | a mutable class as map value, one lookup per row |
| r3 | parse the temperature by hand |
| r4 | fixed point `Int` instead of `Double` |
| r5 | parse the temperature from the end of the line |
| r6 | own 1 MB block reads instead of `Scanner` |
| r7 | own hash table, FNV-1a while looking for `;` |
| r8 | r1 on several goroutines |
| r9 | r7 on several goroutines |
| r10 | r9 and finding `;` eight bytes at a time |

## Kotlin® and the Go it becomes

Goroutines and channels (`R9.kt`):

```kotlin
val resultsCh = Chan<Map<String, R9Stats>>()
for (part in parts) {
    go { r9ProcessPart(inputPath, part.offset, part.size, resultsCh) }
}
```

```go
resultsCh := make(chan map[string]*R9Stats)
for _, part := range parts {
	go func() {
		r9ProcessPart(inputPath, part.Offset, part.Size, resultsCh)
	}()
}
```

Eight bytes as one word (`R10.kt`):

```kotlin
b[i].toUByte().toULong() or
    (b[i + 1].toUByte().toULong() shl 8) or
```

```go
return uint64(uint8(b[i])) | uint64(uint8(b[i+1]))<<8 | uint64(uint8(b[i+2]))<<16 | ...
```

## Lines of code

Without blank lines and comments, counted by `scripts/loc.sh` (run `scripts/fetch-reference.sh` first). Tests and the data generator are left out.

| | original Go | Kotlin® | generated Go |
|---|---:|---:|---:|
| main and r1 to r10 | 1223 | 855 | 1263 |

## Numbers

<!-- numbers -->
`scripts/bench.sh data/m100m.txt`, original and port in turns on a Ryzen 7 3700X (8 cores, 16 threads), Linux, Go 1.27. The ranges are the lowest and the highest run, with typical machine noise. Speed of the port: above 1 the port is faster, below 1 the original.

| Revision | go-1brc | gokt-1brc | Speed of the port |
|---|---:|---:|---:|
| r1 | 19.2 to 19.7 s | 24.0 to 24.1 s | 0.80 to 0.82 |
| r2 | 17.9 to 18.6 s | 14.8 to 16.1 s | 1.11 to 1.26 |
| r3 | 4.8 s | 4.5 s | 1.05 to 1.07 |
| r4 | 4.5 s | 4.3 to 4.4 s | 1.02 to 1.04 |
| r5 | 3.8 s | 3.7 to 3.8 s | 1.00 to 1.02 |
| r6 | 3.3 s | 3.1 to 3.2 s | 1.04 to 1.05 |
| r7 | 2.08 s | 2.39 to 2.42 s | 0.86 to 0.87 |
| r8 | 1.83 to 1.99 s | 3.02 to 3.08 s | 0.59 to 0.66 |
| r9 | 0.22 to 0.24 s | 0.26 to 0.28 s | 0.79 to 0.91 |
| r10 | 0.20 to 0.22 s | 0.23 to 0.25 s | 0.84 to 0.94 |

100 million rows (1.4 GB, in the page cache). r1 to r7 use one goroutine, r8 to r10 all cores.
<!-- /numbers -->

See the [overview](../README.md) for all projects.

## Differences and limits

- The output and the flags are the same as go-1brc's on the acceptance data.
- r1 and r8 allocate one object per row: a Kotlin® class is a pointer in Go, so `copy()` makes a new object where go-1brc copies a struct value in the map. r2 is the Kotlin® form without that cost.
- The generated Go is longer than the hand written one in several files: a `data class` also gets `String`, `HashCode` and `Equals`, used or not.
- r10 reads a word as eight byte loads in the source. The Go compiler merges them into one load but keeps eight bounds checks.
- Error handling is by exceptions: a failing Go call panics and `main` turns it into the message of go-1brc.

## Licences

The port is derived from go-1brc and carries its licence, [LICENSE-go-1brc](LICENSE-go-1brc), which also covers `testdata/split.txt`. The station list of the data generator is described in [tools/create-measurements/NOTICE](tools/create-measurements/NOTICE).
