package eva.sys

import go.github.com.shirou.gopsutil.v4.host.bootTime
import go.github.com.shirou.gopsutil.v4.process.newProcess
import go.os.getpid
import gokotlin.fs.readTextOrNull
import kotlin.test.*

private const val STAT = "291096 (cat) R 291093 291093 291093 0 -1 4194304 132 0 0 0 7 3 0 0 20 0 1 0 24762168 6787072 993 18446744073709551615 94218380804096 0 0 0 0 0 0 0 0 0 17 15 0 0 0 0 0\n"

@Test
fun statFieldsAreCountedFromTheLastParenthesis() {
    val s = parseProcStat(STAT)!!
    assertEquals('R', s.state)
    assertEquals(291093, s.ppid)
    assertEquals(7L, s.utime)
    assertEquals(3L, s.stime)
    assertEquals(24762168L, s.startTicks)
    // A command name with spaces and parentheses must not shift the fields.
    val odd = parseProcStat("42 (a b) (c)) S 1 42 42 0 -1 0 0 0 0 0 250 50 0 0 20 0 3 0 1234 0 0\n")!!
    assertEquals('S', odd.state)
    assertEquals(1, odd.ppid)
    assertEquals(250L, odd.utime)
    assertEquals(50L, odd.stime)
    assertEquals(1234L, odd.startTicks)
    assertEquals(3.0, odd.cpuSeconds)
    assertEquals(12340L + 1_700_000_000_000L, odd.startedMs(1_700_000_000L))
}

@Test
fun malformedStatIsNull() {
    assertNull(parseProcStat(""))
    assertNull(parseProcStat("42 cat R 1 2 3"))
    assertNull(parseProcStat("42 (cat) R 1 2 3\n"), "too few fields")
    assertNull(parseProcStat("42 (cat) R x 42 42 0 -1 0 0 0 0 0 250 50 0 0 20 0 3 0 1234\n"), "a number that is not one")
}

private val STATUS = """
Name:	firefox
Umask:	0022
State:	S (sleeping)
Tgid:	1021
PPid:	1
Uid:	1000	1001	1000	1000
Gid:	1000	1000	1000	1000
VmPeak:	 7000000 kB
VmSize:	 6291456 kB
VmRSS:	 1572864 kB
RssAnon:	 1000000 kB
Threads:	21
""".trimStart()

@Test
fun statusLinesParse() {
    val s = parseProcStatus(STATUS)
    assertEquals("firefox", s.name)
    assertEquals('S', s.state)
    assertEquals(1000, s.uid, "the real UID, the first of four")
    assertEquals(21, s.threads)
    assertEquals(1572864L * 1024L, s.rss)
    assertEquals(6291456L * 1024L, s.vms)
    // A kernel thread has no Vm lines; a name keeps inner spaces, loses outer ones.
    val k = parseProcStatus("Name:\tkworker/0:1 x \nState:\tI (idle)\nUid:\t0\t0\t0\t0\nThreads:\t1\n")
    assertEquals("kworker/0:1 x", k.name)
    assertEquals('I', k.state)
    assertEquals(0, k.uid)
    assertEquals(0L, k.rss)
    assertEquals(0L, k.vms)
    val empty = parseProcStatus("")
    assertEquals(-1, empty.uid)
    assertEquals("", empty.name)
}

@Test
fun namesAndCommandLines() {
    assertEquals("/usr/bin/foo --a b", cmdlineOf("/usr/bin/foo\u0000--a\u0000\u0000b\u0000"))
    assertEquals("", cmdlineOf(""))
    assertEquals("bash", procName("bash", "/bin/bash\u0000"))
    // The kernel cuts names at 15 bytes; the first argument's base name completes them when it starts with the cut one.
    assertEquals("gnome-shell-calendar-server", procName("gnome-shell-cal", "/usr/libexec/gnome-shell-calendar-server\u0000"))
    assertEquals("gnome-shell-cal", procName("gnome-shell-cal", "/usr/bin/other\u0000"))
    assertEquals("kworker/u8:2-ev", procName("kworker/u8:2-ev", ""))
    assertEquals("b", baseName("/a/b/"))
    assertEquals("/", baseName("///"))
    assertEquals(".", baseName(""))
    assertEquals("x", baseName("x"))
    assertEquals("D", stateLetterOf('D'))
    assertEquals("t", stateLetterOf('t'))
}

/** The parsers give what gopsutil gives for this test process (the values that can move between two reads are compared loosely). */
@Test
fun ownProcessMatchesGopsutil() {
    val pid = getpid()
    val p = newProcess(pid)
    val name = p.name()
    val cmdline = p.cmdline()
    val ppid = p.ppid()
    val created = p.createTime()
    val status0 = p.status()
    val mi = p.memoryInfo()
    val times = p.times()
    val dir = "/proc/" + pid.toString()
    val stText = readTextOrNull("$dir/stat")!!
    val statusText = readTextOrNull("$dir/status")!!
    val raw = readTextOrNull("$dir/cmdline")!!
    val st = parseProcStat(stText)!!
    val status = parseProcStatus(statusText)
    assertEquals(ppid, st.ppid)
    assertEquals(name, procName(status.name, raw))
    assertEquals(cmdline, cmdlineOf(raw))
    assertEquals(created, st.startedMs(bootTime().toLong()))
    assertEquals(stateLetter(if (status0.isNotEmpty()) status0[0] else ""), stateLetterOf(st.state))
    assertEquals(p.uids()[0].toInt(), status.uid)
    assertTrue(status.threads >= 1)
    // Memory and CPU time move between the reads: same order of magnitude, never backwards.
    assertTrue(status.vms > 0L && mi.vms.toLong() > 0L)
    assertTrue(status.rss > mi.rss.toLong() / 2L && status.rss < mi.rss.toLong() * 2L, "rss " + status.rss.toString() + " vs " + mi.rss.toString())
    assertTrue(st.cpuSeconds >= times.user + times.system)
}

@Test
fun theSystemSourceSamplesProcesses() {
    val src = SystemSource()
    src.sample()
    val s = src.sample()
    val me = s.procs.firstOrNull { it.pid == getpid() }
    assertNotNull(me)
    assertTrue(me.name.isNotEmpty())
    assertTrue(me.started > 0L)
    assertTrue(me.rss > 0L)
    assertTrue(s.procs.size > 1)
}
