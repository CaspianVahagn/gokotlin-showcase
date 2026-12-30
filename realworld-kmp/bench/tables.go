package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"os"
	"slices"
	"strconv"
	"strings"
)

type result struct {
	Program     string  `json:"program"`
	Scenario    string  `json:"scenario"`
	Cpus        string  `json:"cpus"`
	Connections int     `json:"connections"`
	Rate        float64 `json:"rate"`
	Failed      int     `json:"failed"`
	RPS         float64 `json:"rps"`
	P50         float64 `json:"p50_ms"`
	P99         float64 `json:"p99_ms"`
	Cores       float64 `json:"cpu_cores"`
	CPU         float64 `json:"cpu_us_per_request"`
	RSSMean     float64 `json:"rss_mean_mb"`
	RSSHigh     float64 `json:"rss_high_mb"`
	ClientCores float64 `json:"client_cores"`
	ClientCPUs  int     `json:"client_cpus"`

	StartMs *float64 `json:"start_ms"` // only of bench start
	RSS     float64  `json:"rss_mb"`
	CPUMs   float64  `json:"cpu_ms"`
	StopMs  float64  `json:"stop_ms"`

	Note string `json:"note"`
}

// tables prints the medians of result files as Markdown; lowest and highest in brackets where runs may differ.
func tables(files []string) {
	var starts, loads []result
	var programs, notes []string
	for _, name := range files {
		file, err := os.Open(name)
		if err != nil {
			fail(err.Error())
		}
		lines := bufio.NewScanner(file)
		lines.Buffer(nil, 1<<24)
		for lines.Scan() {
			var r result
			if err := json.Unmarshal(lines.Bytes(), &r); err != nil {
				fail(name + ": " + err.Error())
			}
			if r.Note != "" {
				notes = append(notes, r.Note)
				continue
			}
			if !slices.Contains(programs, r.Program) {
				programs = append(programs, r.Program)
			}
			if r.StartMs != nil {
				starts = append(starts, r)
			} else {
				loads = append(loads, r)
			}
		}
		if err := lines.Err(); err != nil {
			fail(name + ": " + err.Error())
		}
		_ = file.Close()
	}

	if len(starts) > 0 {
		table("Start", programs, []string{"until the first answer, ms", "CPU time, ms", "memory, MB", "stop after SIGTERM, ms"}, func(row, program string) string {
			runs := of(starts, func(r result) bool { return r.Program == program })
			switch row {
			case "until the first answer, ms":
				return spread(runs, 1, func(r result) float64 { return *r.StartMs })
			case "CPU time, ms":
				return median(runs, 0, func(r result) float64 { return r.CPUMs })
			case "memory, MB":
				return median(runs, 0, func(r result) float64 { return r.RSS })
			}
			return median(runs, 0, func(r result) float64 { return r.StopMs })
		})
	}

	type setting struct {
		cpus        string
		connections int
		rate        float64
	}
	var settings []setting
	for _, r := range loads {
		if s := (setting{r.Cpus, r.Connections, r.Rate}); !slices.Contains(settings, s) {
			settings = append(settings, s)
		}
	}
	for _, s := range settings {
		here := of(loads, func(r result) bool { return s == setting{r.Cpus, r.Connections, r.Rate} })
		var scenarios, columns []string
		for _, r := range here {
			if !slices.Contains(scenarios, r.Scenario) {
				scenarios = append(scenarios, r.Scenario)
			}
		}
		for _, p := range programs {
			if slices.ContainsFunc(here, func(r result) bool { return r.Program == p }) {
				columns = append(columns, p)
			}
		}
		title := threads(s.cpus) + ", in memory, 1 connection"
		if s.connections > 0 {
			title = fmt.Sprintf("%s, database file, connections: %d", threads(s.cpus), s.connections)
		}
		if s.rate > 0 {
			title += fmt.Sprintf(", %.0f requests per second", s.rate)
		}
		cell := func(show func([]result) string) func(row, program string) string {
			return func(row, program string) string {
				return show(of(here, func(r result) bool { return r.Scenario == row && r.Program == program }))
			}
		}
		table(title+": requests per second", columns, scenarios, cell(func(runs []result) string { return spread(runs, 0, func(r result) float64 { return r.RPS }) }))
		table(title+": latency p50 / p99, ms", columns, scenarios, cell(func(runs []result) string {
			return median(runs, 1, func(r result) float64 { return r.P50 }) + " / " + median(runs, 1, func(r result) float64 { return r.P99 })
		}))
		table(title+": CPU time per request, microseconds (cores in use)", columns, scenarios, cell(func(runs []result) string {
			return median(runs, 0, func(r result) float64 { return r.CPU }) + " (" + median(runs, 1, func(r result) float64 { return r.Cores }) + ")"
		}))
		table(title+": memory mean / highest, MB", columns, scenarios, cell(func(runs []result) string {
			return median(runs, 0, func(r result) float64 { return r.RSSMean }) + " / " + median(runs, 0, func(r result) float64 { return r.RSSHigh })
		}))
	}

	for _, r := range loads {
		name := fmt.Sprintf("%s, %s, %s, connections %d", r.Program, r.Scenario, threads(r.Cpus), r.Connections)
		if r.Failed > 0 {
			notes = append(notes, fmt.Sprintf("%s: %d requests failed", name, r.Failed))
		}
		if r.ClientCPUs > 0 && r.ClientCores > 0.8*float64(r.ClientCPUs) {
			notes = append(notes, fmt.Sprintf("%s: the clients used %.1f of their %d threads and may be the limit", name, r.ClientCores, r.ClientCPUs))
		}
	}
	for _, n := range notes {
		fmt.Println("- " + n)
	}
}

func table(title string, columns, rows []string, cell func(row, column string) string) {
	fmt.Printf("%s\n\n| | %s |\n|---|%s\n", title, strings.Join(columns, " | "), strings.Repeat("---:|", len(columns)))
	for _, row := range rows {
		fmt.Printf("| %s |", row)
		for _, c := range columns {
			fmt.Printf(" %s |", cell(row, c))
		}
		fmt.Println()
	}
	fmt.Println()
}

func of(results []result, wanted func(result) bool) []result {
	return slices.DeleteFunc(slices.Clone(results), func(r result) bool { return !wanted(r) })
}

func values(runs []result, value func(result) float64) []float64 {
	var v []float64
	for _, r := range runs {
		v = append(v, value(r))
	}
	slices.Sort(v)
	return v
}

func median(runs []result, digits int, value func(result) float64) string {
	v := values(runs, value)
	if len(v) == 0 {
		return "-"
	}
	return number((v[(len(v)-1)/2]+v[len(v)/2])/2, digits)
}

func spread(runs []result, digits int, value func(result) float64) string {
	v := values(runs, value)
	if len(v) < 2 {
		return median(runs, digits, value)
	}
	return fmt.Sprintf("%s (%s to %s)", median(runs, digits, value), number(v[0], digits), number(v[len(v)-1], digits))
}

// number writes 12345.6 as 12,346.
func number(f float64, digits int) string {
	text := strconv.FormatFloat(f, 'f', digits, 64)
	whole, rest, _ := strings.Cut(text, ".")
	for i := len(whole) - 3; i > 0; i -= 3 {
		whole = whole[:i] + "," + whole[i:]
	}
	if rest != "" {
		return whole + "." + rest
	}
	return whole
}

// threads counts the cores of a taskset list as 0-3,8-11.
func threads(cpus string) string {
	if cpus == "" {
		return "all threads"
	}
	n := 0
	for part := range strings.SplitSeq(cpus, ",") {
		from, to, isRange := strings.Cut(part, "-")
		a, _ := strconv.Atoi(from)
		b := a
		if isRange {
			b, _ = strconv.Atoi(to)
		}
		n += b - a + 1
	}
	if n == 1 {
		return "1 thread"
	}
	return strconv.Itoa(n) + " threads"
}
