package gokt1brc

import go.bufio.newWriter
import go.bytes.Buffer
import go.flag.*
import go.fmt.fprintf
import go.fmt.fprintln
import go.io.Writer
import go.os.create
import go.os.exit
import go.os.stderr
import go.os.stdout
import go.runtime.numCPU
import go.runtime.pprof.startCPUProfile
import go.runtime.pprof.stopCPUProfile
import go.time.Duration
import go.time.now
import go.time.since

typealias RevisionFunc = (String, Writer) -> Unit

val revisionFuncs: List<RevisionFunc> = listOf(::r1, ::r2, ::r3, ::r4, ::r5, ::r6, ::r7, ::r8, ::r9, ::r10)

var maxGoroutines = 0

fun main() {
    val cpuProfileFlag = string("cpuprofile", "", "write CPU profile to file")
    val revisionFlag = int("revision", revisionFuncs.size, "revision of solution to run")
    val goroutinesFlag = int("goroutines", 0, "num goroutines for parallel solutions (default NumCPU)")
    val benchAllFlag = bool("benchall", false, "benchmark all solutions")
    usage = {
        fprintf(commandLine!!.output()!!, "Usage: gokt-1brc [-cpuprofile=PROFILE] [-revision=N] INPUTFILE\n")
        printDefaults()
    }
    parse()
    val cpuProfile = cpuProfileFlag!!
    val revision = revisionFlag!!
    val goroutines = goroutinesFlag!!
    val benchAll = benchAllFlag!!

    if (revision < 1 || revision > revisionFuncs.size) {
        fprintf(stderr, "invalid revision %d\n", revision)
        exit(1)
    }
    maxGoroutines = if (goroutines == 0) numCPU() else goroutines

    val args = args()
    if (args.isEmpty()) {
        usage!!()
        exit(2)
    }

    // Errors end the program as in go-1brc: "error: ..." and exit status 1. Go errors are GoError, failed checks IllegalStateException.
    try {
        solve(args[0], revision, cpuProfile, benchAll)
    } catch (e: GoError) {
        fail(e)
    } catch (e: IllegalStateException) {
        fail(e)
    }
}

private fun solve(inputPath: String, revision: Int, cpuProfile: String, benchAll: Boolean) {
    val size = go.os.stat(inputPath).size()

    if (cpuProfile != "") {
        startCPUProfile(create(cpuProfile))
        defer { stopCPUProfile() }
    }

    if (benchAll) {
        benchmarkAll(inputPath)
        return
    }

    val start = now()
    val output = newWriter(stdout)
    revisionFuncs[revision - 1](inputPath, output)
    output.flush()
    fprintf(stderr, "Processed %.1fMB in %s\n", size.toDouble() / (1024 * 1024), since(start))
}

private fun fail(e: Exception) {
    fprintln(stderr, "error: ${e.message}")
    exit(1)
}

fun benchmarkAll(inputPath: String) {
    val tries = 5
    val expectedBuf = Buffer()
    r1(inputPath, expectedBuf)
    val expected = expectedBuf.string()

    var r1Best = Duration(0)
    for ((i, rf) in revisionFuncs.withIndex()) {
        fprintf(stderr, "r%d: ", i + 1)
        var bestTime = Duration(Long.MAX_VALUE)
        repeat(tries) {
            val output = Buffer()
            val start = now()
            rf(inputPath, output)
            val elapsed = since(start)
            fprintf(stderr, "%v ", elapsed)
            if (elapsed < bestTime) bestTime = elapsed
            if (i == 0) r1Best = bestTime
            check(output.string() == expected) { "r${i + 1} didn't give correct result" }
        }
        fprintf(stderr, "- best: %v (%.2fx as fast as r1)\n", bestTime, r1Best.toLong().toDouble() / bestTime.toLong().toDouble())
    }
}
