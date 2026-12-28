package eva.settings

import go.path.filepath.join
import go.testing.T
import gokotlin.fs.readTextOrNull
import gokotlin.fs.writeAtomic
import kotlin.test.*

@Test
fun settingsSurviveAJsonRoundTrip() {
    val s = Settings(
        theme = "kanagawa",
        refreshMs = 500,
        layout = "process",
        panels = Panels(cpu = false, network = false),
        splits = mapOf("full.h" to 0.7, "full.v" to 0.4),
    )
    val back = parseSettings(s.toJsonText())
    assertEquals(s, back)
}

@Test
fun jsonUsesThePropertyNames() {
    val text = Settings().toJsonText()
    for (key in listOf("\"theme\"", "\"refreshMs\"", "\"layout\"", "\"panels\"", "\"splits\"", "\"processes\"")) {
        assertTrue(text.contains(key), "$key in $text")
    }
}

@Test
fun missingKeysKeepTheirDefaults() {
    val s = parseSettings("{\"theme\": \"rosepine\"}")
    assertEquals("rosepine", s.theme)
    assertEquals(1000, s.refreshMs)
    assertEquals("full", s.layout)
    assertEquals(Panels(), s.panels)
}

@Test
fun normalizeRepairsAHandEditedFile() {
    val s = parseSettings(
        "{\"theme\": \"Rose-Pine\", \"refreshMs\": 1700, \"layout\": \"nonsense\", \"panels\": null, " +
            "\"splits\": {\"a\": 0.01, \"b\": 5, \"c\": 0.5}}",
    )
    assertEquals("rosepine", s.theme)
    assertEquals(2000, s.refreshMs, "the nearest offered rate")
    assertEquals("full", s.layout)
    assertEquals(Panels(), s.panels)
    assertEquals(mapOf("a" to 0.1, "b" to 0.9, "c" to 0.5), s.splits)
    assertEquals("default", Settings(theme = "nope").normalized().theme)
    assertEquals(250, Settings(refreshMs = -5).normalized().refreshMs)
}

@Test
fun brokenJsonIsAnErrorAndLoadFallsBackToDefaults(t: T) {
    assertFails { parseSettings("{ not json") }
    val path = join(t.tempDir(), "settings.json")
    writeAtomic(path) { writeString("{ not json") }
    var reason = ""
    val s = loadSettings(path) { reason = it }
    assertEquals(Settings().normalized(), s)
    assertTrue(reason.startsWith("settings: "), reason)
}

@Test
fun aMissingFileGivesDefaultsWithoutError(t: T) {
    var called = false
    val s = loadSettings(join(t.tempDir(), "nope", "settings.json")) { called = true }
    assertEquals(Settings().normalized(), s)
    assertFalse(called)
}

@Test
fun saveCreatesTheDirectoryAndLoadReadsItBack(t: T) {
    val path = join(t.tempDir(), "eva-absolute-monitor", "settings.json")
    val s = Settings(theme = "rosepine", refreshMs = 250, layout = "minimal", splits = mapOf("process.h" to 0.6))
    saveSettings(path, s)
    assertEquals(s, loadSettings(path))
    assertTrue(readTextOrNull(path)!!.endsWith("}\n"))
}

@Test
fun theFileOfTheFormerNameIsTakenOverAndKept(t: T) {
    val dir = t.tempDir()
    val path = join(dir, "eva-absolute-monitor", "settings.json")
    val former = join(dir, "eva-ui-task-manager", "settings.json")
    saveSettings(former, Settings(theme = "kanagawa"))
    val before = readTextOrNull(former)

    val taken = loadSettings(path, former)
    assertEquals("kanagawa", taken.theme, "the new file is missing, so the former one is read")

    saveSettings(path, taken.copy(theme = "rosepine"))
    assertEquals("rosepine", loadSettings(path, former).theme, "the new file wins once it is there")
    assertEquals(before, readTextOrNull(former), "the former file is neither changed nor deleted")
    assertTrue(formerSettingsPath().endsWith("eva-ui-task-manager/settings.json"))
}

@Test
fun presetsAndPanelToggles() {
    assertEquals(LayoutPreset.PROCESS, LayoutPreset.byId("process"))
    assertEquals(LayoutPreset.MINIMAL, LayoutPreset.byId("MINIMAL"))
    assertNull(LayoutPreset.byId("x"))
    assertEquals(LayoutPreset.FULL, Settings(layout = "x").preset)
    val p = Panels().toggled(PanelId.DISK)
    assertFalse(p.isOn(PanelId.DISK))
    assertTrue(p.isOn(PanelId.CPU))
    assertTrue(p.toggled(PanelId.DISK).isOn(PanelId.DISK))
    assertTrue(defaultSettingsPath().endsWith("eva-absolute-monitor/settings.json"))
}
