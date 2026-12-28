package eva.sys

import go.os.getpid
import go.os.getuid
import kotlin.test.*

@Test
fun historyKeepsTheNewestValues() {
    val h = History(3)
    assertEquals(0.0, h.last())
    h.push(1.0)
    h.push(2.0)
    assertEquals(listOf(0.0, 1.0, 2.0), h.padded().toList(), "padded at the front")
    h.push(3.0)
    h.push(4.0)
    assertEquals(3, h.size)
    assertEquals(2.0, h[0])
    assertEquals(4.0, h.last())
    assertEquals(4.0, h.max())
    assertEquals(listOf(2.0, 3.0, 4.0), h.padded().toList())
    assertFailsWith<IndexOutOfBoundsException> { h[3] }
    h.clear()
    assertEquals(0, h.size)
}

@Test
fun cpuUsageFromCumulativeTimes() {
    assertEquals(0.25, cpuUsage(CpuTimes(10.0, 100.0), CpuTimes(15.0, 120.0)))
    assertEquals(0.0, cpuUsage(CpuTimes(10.0, 100.0), CpuTimes(10.0, 100.0)), "no time passed")
    assertEquals(0.0, cpuUsage(CpuTimes(10.0, 100.0), CpuTimes(5.0, 120.0)), "counter went back")
    assertEquals(1.0, cpuUsage(CpuTimes(0.0, 0.0), CpuTimes(30.0, 20.0)), "capped")
}

@Test
fun rateIsZeroOnReset() {
    assertEquals(512.0, rate(1000, 2024, 2.0))
    assertEquals(0.0, rate(5000, 10, 1.0))
    assertEquals(0.0, rate(0, 10, 0.0))
}

@Test
fun stateNamesAndLetters() {
    assertEquals("RUNNING", stateName("R"))
    assertEquals("UNKNOWN", stateName(""))
    assertEquals("R", stateLetter("running"))
    assertEquals("D", stateLetter("disk-sleep"))
    assertEquals("?", stateLetter(""))
    assertEquals("Q", stateLetter("queued"))
}

@Test
fun ownerUidOfALiveAndAnExitedProcess() {
    assertEquals(getuid(), ownerUid(getpid()), "the kill guard's owner check")
    assertNull(ownerUid(99999999), "above any pid_max: no such process")
}

@Test
fun partitionAndFilesystemNames() {
    assertTrue(isPartitionName("sda1"))
    assertFalse(isPartitionName("sda"))
    assertTrue(isPartitionName("nvme0n1p2"))
    assertFalse(isPartitionName("nvme0n1"))
    assertTrue(isPartitionName("mmcblk0p1"))
    assertTrue(isPartitionName("loop3"))
    assertFalse(isRealFs("tmpfs", "/tmp"))
    assertFalse(isRealFs("ext4", "/snap/core/1"))
    assertTrue(isRealFs("ext4", "/"))
    assertTrue(isRealFs("btrfs", "/home"))
}

@Test
fun virtualInterfacesDoNotCount() {
    assertFalse(isPhysicalNic("lo"))
    assertFalse(isPhysicalNic("veth12ab"))
    assertFalse(isPhysicalNic("br-1c9a03d36b06"))
    assertFalse(isPhysicalNic("docker0"))
    assertTrue(isPhysicalNic("eth0"))
    assertTrue(isPhysicalNic("wlp3s0"))
    assertTrue(isPhysicalNic("enp5s0"))
}

@Test
fun demoSourceIsDeterministic() {
    val a = DemoSource(seed = 3)
    val b = DemoSource(seed = 3)
    repeat(5) {
        val x = a.sample()
        val y = b.sample()
        assertEquals(x.cores, y.cores)
        assertEquals(x.procs.map { it.cpu }, y.procs.map { it.cpu })
    }
    val s = a.sample()
    assertEquals(16, s.cores.size)
    for (c in s.cores) assertTrue(c >= 0.0 && c <= 1.0, "core load $c")
    assertTrue(s.procs.any { it.uid == s.myUid } && s.procs.any { it.uid != s.myUid })
}
