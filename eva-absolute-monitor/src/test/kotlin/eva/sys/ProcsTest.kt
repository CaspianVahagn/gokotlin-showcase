package eva.sys

import kotlin.test.*

private fun proc(pid: Int, ppid: Int, name: String, cpu: Double = 0.0, rss: Long = 0, user: String = "pilot", cmd: String = ""): ProcInfo =
    ProcInfo(pid, ppid, name, user, 1000, cpu, rss, 0, 1, "S", cmd, 0)

private val sample = listOf(
    proc(1, 0, "init", cpu = 0.1, rss = 10, user = "root", cmd = "/sbin/init"),
    proc(20, 1, "shell", cpu = 2.0, rss = 300),
    proc(30, 20, "editor", cpu = 40.0, rss = 900, cmd = "editor --file notes.txt"),
    proc(31, 20, "Browser", cpu = 15.0, rss = 2000),
    proc(40, 1, "daemon", cpu = 15.0, rss = 50, user = "root"),
)

private fun pids(rows: List<ProcRow>): List<Int> = rows.map { it.proc.pid }

@Test
fun sortsByEveryKeyBothWays() {
    assertEquals(listOf(30, 31, 40, 20, 1), pids(queryProcs(sample, ProcQuery(SortKey.CPU, true))), "ties broken by pid")
    assertEquals(listOf(1, 20, 31, 40, 30), pids(queryProcs(sample, ProcQuery(SortKey.CPU, false))), "ties stay in pid order both ways")
    assertEquals(listOf(31, 30, 20, 40, 1), pids(queryProcs(sample, ProcQuery(SortKey.MEM, true))))
    assertEquals(listOf(31, 40, 30, 1, 20), pids(queryProcs(sample, ProcQuery(SortKey.NAME, false))), "case-insensitive")
    assertEquals(listOf(1, 20, 30, 31, 40), pids(queryProcs(sample, ProcQuery(SortKey.PID, false))))
    assertEquals(listOf(20, 30, 31, 1, 40), pids(queryProcs(sample, ProcQuery(SortKey.USER, false))))
}

@Test
fun filterMatchesNameUserCommandOrPidPrefix() {
    assertEquals(listOf(30), pids(queryProcs(sample, ProcQuery(filter = "NOTES"))))
    assertEquals(listOf(40, 1), pids(queryProcs(sample, ProcQuery(filter = "root"))))
    assertEquals(listOf(30, 31), pids(queryProcs(sample, ProcQuery(filter = "3"))), "pid prefix")
    assertEquals(5, queryProcs(sample, ProcQuery(filter = "  ")).size)
    assertTrue(queryProcs(sample, ProcQuery(filter = "zzz")).isEmpty())
}

@Test
fun treeOrdersParentsFirstWithDepths() {
    val rows = queryProcs(sample, ProcQuery(SortKey.CPU, true, tree = true))
    assertEquals(listOf(1, 40, 20, 30, 31), pids(rows))
    assertEquals(listOf(0, 1, 1, 2, 2), rows.map { it.depth })
}

@Test
fun treeOfAFilteredSetMakesOrphansRoots() {
    val rows = queryProcs(sample, ProcQuery(SortKey.PID, false, filter = "e", tree = true))
    // init (cmd /sbin/init has no e... but "shell", "editor", "Browser", "daemon" do); shell's parent is gone.
    assertEquals(listOf(20, 30, 31, 40), pids(rows))
    assertEquals(listOf(0, 1, 1, 0), rows.map { it.depth })
}

@Test
fun aParentCycleDoesNotHangOrDropProcesses() {
    val cyc = listOf(proc(5, 6, "a"), proc(6, 5, "b"), proc(7, 7, "self"))
    val rows = queryProcs(cyc, ProcQuery(SortKey.PID, false, tree = true))
    assertEquals(listOf(7, 5, 6), pids(rows))
}

@Test
fun headerClickTogglesOrStartsInTheNaturalDirection() {
    val q = ProcQuery(SortKey.CPU, true)
    assertEquals(ProcQuery(SortKey.CPU, false), q.toggled(SortKey.CPU))
    assertEquals(ProcQuery(SortKey.NAME, false), q.toggled(SortKey.NAME))
    assertEquals(ProcQuery(SortKey.MEM, true), q.toggled(SortKey.NAME).toggled(SortKey.MEM))
}

@Test
fun scrollIsClampedToFullPages() {
    assertEquals(0, clampScroll(-3, 100, 10))
    assertEquals(90, clampScroll(95, 100, 10))
    assertEquals(0, clampScroll(5, 4, 10))
    assertEquals(42, clampScroll(42, 100, 10))
}
