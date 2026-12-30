package eva

import eva.settings.Settings
import eva.sys.FAULT_SAMPLES
import eva.sys.Fault
import eva.sys.Feed
import eva.sys.Snapshot
import eva.sys.Source
import go.testing.T
import kotlin.test.*

/** A source whose [sample] throws while [broken]. */
private class BrokenSource : Source {
    var broken = true
    var parts: List<Fault> = emptyList()

    override fun sample(): Snapshot {
        if (broken) throw IllegalStateException("no /proc\nhere")
        return Snapshot(time = 1, faults = parts)
    }
}

@Test
fun aSampleThatAlwaysFailsIsShownToTheUser() {
    val source = BrokenSource()
    val feed = Feed(source, 1000)
    var redraws = 0
    feed.onSample = { redraws++ }
    val app = App(Settings(), null, feed, false)

    repeat(FAULT_SAMPLES - 1) { feed.step() }
    app.tick(0.0)
    assertEquals("", app.sampleFault, "a passing failure is not shown")
    assertEquals(0, redraws)

    feed.step()
    assertEquals(1, redraws, "the fault asks for a redraw")
    app.tick(0.0)
    assertEquals("SAMPLE FAILED // SAMPLER: NO /PROC HERE", app.sampleFault)

    source.broken = false
    feed.step()
    app.tick(0.0)
    assertEquals("", app.sampleFault, "gone with the next good sample")
    assertEquals(1, app.samples)
}

@Test
fun aPartThatFailsInEverySampleIsShown() {
    val source = BrokenSource()
    source.broken = false
    source.parts = listOf(Fault("CPU", "denied"), Fault("NETWORK", "denied"))
    val feed = Feed(source, 1000)
    repeat(FAULT_SAMPLES) { feed.step() }
    assertEquals("SAMPLE FAILED // CPU (+1 MORE): DENIED", feed.fault())
    assertNotNull(feed.take(), "the rest of the sample is shown")
}
