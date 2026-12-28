// create-measurements writes a 1BRC input file: N lines "<station>;<temp>" for the 413 stations of the
// reference generator (gunnarmorling/1brc CreateMeasurements.java), temperatures normally distributed
// around each station's mean with standard deviation 10, one decimal, clamped to [-99.9, 99.9].
//
// Usage: go run ./tools/create-measurements -rows 100000000 -out data/measurements-100m.txt
package main

import (
	"bufio"
	_ "embed"
	"flag"
	"fmt"
	"math"
	"math/rand/v2"
	"os"
	"strconv"
	"strings"
)

//go:embed stations.txt
var stationsTxt string

type station struct {
	name string
	mean float64
}

func main() {
	rows := flag.Int("rows", 1_000_000, "number of rows")
	out := flag.String("out", "measurements.txt", "output file")
	seed := flag.Uint64("seed", 1, "random seed (deterministic output)")
	flag.Parse()

	var stations []station
	for _, line := range strings.Split(strings.TrimSpace(stationsTxt), "\n") {
		name, mean, _ := strings.Cut(line, ";")
		m, err := strconv.ParseFloat(mean, 64)
		if err != nil {
			panic(err)
		}
		stations = append(stations, station{name, m})
	}

	f, err := os.Create(*out)
	if err != nil {
		panic(err)
	}
	w := bufio.NewWriterSize(f, 1<<20)
	r := rand.New(rand.NewPCG(*seed, *seed))
	buf := make([]byte, 0, 128)
	for i := 0; i < *rows; i++ {
		s := stations[r.IntN(len(stations))]
		t := math.Round((s.mean+r.NormFloat64()*10)*10) / 10
		t = max(-99.9, min(99.9, t))
		buf = append(buf[:0], s.name...)
		buf = append(buf, ';')
		buf = strconv.AppendFloat(buf, t, 'f', 1, 64)
		buf = append(buf, '\n')
		w.Write(buf)
	}
	if err := w.Flush(); err != nil {
		panic(err)
	}
	if err := f.Close(); err != nil {
		panic(err)
	}
	fmt.Fprintf(os.Stderr, "wrote %d rows to %s\n", *rows, *out)
}
