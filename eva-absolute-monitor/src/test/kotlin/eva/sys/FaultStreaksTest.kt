package eva.sys

import go.testing.T
import kotlin.test.*

@Test
fun failuresThatDoNotFollowEachOtherAreNotShown() {
    val streaks = FaultStreaks()
    repeat(FAULT_SAMPLES * 3) { i ->
        assertEquals("", streaks.observe(if (i % 2 == 0) listOf(Fault("DISK IO", "busy")) else emptyList()))
    }
}
