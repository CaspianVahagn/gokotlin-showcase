package eva.theme

import kotlin.test.*

@Test
fun parseHexAcceptsShortLongAndAlphaForms() {
    assertEquals(Rgb(0x0B, 0x0A, 0x0A), parseHex("#0B0A0A"))
    assertEquals(Rgb(0xE8, 0x64, 0x1B), parseHex("e8641b"))
    assertEquals(Rgb(0xFF, 0x88, 0x00), parseHex("#F80"))
    assertEquals(Rgb(1, 2, 3, 0x80), parseHex("#01020380"))
}

@Test
fun parseHexRejectsGarbage() {
    for (bad in listOf("", "#", "#12", "#12345", "#GGGGGG", "#1234567", "red", "#0B0A0A0A0")) {
        assertNull(parseHex(bad), "'$bad'")
    }
}

@Test
fun hexRoundTrips() {
    for (p in Themes.all) {
        for (c in listOf(p.background, p.frame, p.ok, p.danger)) assertEquals(c, parseHex(c.hex()))
    }
}

@Test
fun defaultSchemeHasTheGivenColours() {
    val d = Themes.nominal
    assertEquals("#0B0A0A", d.background.hex().uppercase())
    assertEquals("#E8641B", d.frame.hex().uppercase())
    assertEquals("#5BF5B0", d.ok.hex().uppercase())
    assertEquals("#D81E2C", d.danger.hex().uppercase())
}

@Test
fun themesByNameIgnoreCaseAndSeparators() {
    assertEquals("rosepine", Themes.byName("Rose-Pine")?.name)
    assertEquals("rosepine", Themes.byName("rose_pine")?.name)
    assertEquals("kanagawa", Themes.byName("KANAGAWA")?.name)
    assertNull(Themes.byName("solarized"))
    assertEquals("default", Themes.byNameOrDefault("solarized").name)
}

@Test
fun nextThemeWrapsAround() {
    assertEquals("rosepine", Themes.next("default").name)
    assertEquals("kanagawa", Themes.next("rosepine").name)
    assertEquals("default", Themes.next("kanagawa").name)
    assertEquals("default", Themes.next("unknown").name, "unknown starts from the first")
}

@Test
fun levelsPickOkWarnDanger() {
    assertEquals(Role.Ok, levelRole(0.2))
    assertEquals(Role.Warn, levelRole(0.6))
    assertEquals(Role.Danger, levelRole(0.85))
    assertEquals(Role.Danger, levelRole(0.5, warnAt = 0.3, dangerAt = 0.5))
    assertEquals(Themes.nominal.warn, Themes.nominal.level(0.7))
}

@Test
fun mixAndAlpha() {
    val a = Rgb(0, 0, 0)
    val b = Rgb(200, 100, 50)
    assertEquals(Rgb(100, 50, 25), a.mix(b, 0.5))
    assertEquals(a, a.mix(b, 0.0))
    assertEquals(b, a.mix(b, 1.0))
    assertEquals(128, b.alpha(0.5).a)
}
