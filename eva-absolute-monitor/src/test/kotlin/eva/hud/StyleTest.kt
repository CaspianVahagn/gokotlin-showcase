package eva.hud

import eva.theme.Role
import kotlin.test.*

private fun spec(vararg s: Style): Spec {
    val sp = Spec()
    for (t in s) sp.apply(t)
    return sp
}

@Test
fun laterTokensWinAndPaddingsAddUp() {
    val s = spec(w(10), w(20), p(4), px(2), pt(1))
    assertEquals(20f, s.width)
    assertEquals(6f, s.padLeft)
    assertEquals(5f, s.padTop)
    assertEquals(6f, s.padRight)
    assertEquals(4f, s.padBottom)
}

@Test
fun condAppliesItsTokensOnlyWhenOn() {
    assertEquals(Role.Danger, spec(fg(Role.Ok), cond(true, fg(Role.Danger), bold)).fg)
    val off = spec(fg(Role.Ok), cond(false, fg(Role.Danger), bold))
    assertEquals(Role.Ok, off.fg)
    assertFalse(off.bold)
}

@Test
fun stylesGroupsTokensForMoreThanEightSlots() {
    val s = spec(styles(chamfer(12), bg(Role.Surface, 0.5)), gap(3))
    assertEquals(12f, s.chamfer)
    assertEquals(Role.Surface, s.bg)
    assertEquals(0.5, s.bgAlpha)
    assertEquals(3f, s.gap)
}

@Test
fun hoverIsKeptAsideAndAppliedOnTop() {
    val s = spec(bg(Role.Surface), hover(bg(Role.Frame, 0.2)))
    assertEquals(Role.Surface, s.bg, "hover tokens do not apply until hovered")
    val h = s.with(s.hover)
    assertEquals(Role.Frame, h.bg)
    assertEquals(0.2, h.bgAlpha)
}

@Test
fun elementTokenSlotsResolveInOrder() {
    val n = ui { row(gap(4), grow(2), justifyBetween, itemsCenter) {} }[0]
    assertEquals(4f, n.spec.gap)
    assertEquals(2f, n.spec.grow)
    assertEquals(ALIGN_BETWEEN, n.spec.justify)
    assertEquals(ALIGN_CENTER, n.spec.items)
    assertEquals(1, spec(colSpan(0)).colSpan, "a span below one is one")
}

@Test
fun fitTextCutsWithAnEllipsis() {
    val full = textWidth("ABCDE", 10f)
    assertEquals("ABCDE", fitText("ABCDE", full, 10f))
    val cut = fitText("ABCDE", full - 1f, 10f)
    assertTrue(cut.endsWith("…") && cut != "ABCDE…", cut)
    assertTrue(textWidth(cut, 10f) <= full - 1f)
    assertEquals("", fitText("ABCDE", 3f, 10f), "not even the ellipsis fits")
    assertEquals("", fitText("ABCDE", 0f, 10f))
}

@Test
fun textWidthIsTheSumOfTheAdvances() {
    // gg does not kern: a width is the sum over the characters.
    assertEquals(textWidth("CPU", 12f) + textWidth(" 12.5%", 12f), textWidth("CPU 12.5%", 12f))
    assertEquals(0f, textWidth("", 10f))
}

@Test
fun theHudFontIsMonospacedInWholePixels() {
    // Overpass Mono: every printable ASCII glyph has one advance, which gg rounds to whole pixels
    // (6 px at 9 px, 7 at 12, 9 at 14, 18 at 30), regular and bold, so columns padded with spaces line up.
    val expected = listOf(9f to 6f, 12f to 7f, 14f to 9f, 30f to 18f)
    for (bold in listOf(false, true)) {
        for ((size, adv) in expected) {
            for (code in 0x20 until 0x7f) {
                assertEquals(adv, textWidth(code.toChar().toString(), size, bold), "advance at " + size.toString())
            }
        }
    }
    assertEquals(330f, textWidth("CTRL+C COPIES THE TOOLTIP OR THE TEXT UNDER THE POINTER", 9f))
    assertEquals(84f, textWidth("1021 firefox", 12f), "twelve cells of 7 px")
}

@Test
fun theKeikokuIconIsReadFromTheEmbeddedSvg() {
    val icon = keikoku()
    assertEquals(2000f, icon.w)
    assertEquals(1000f, icon.h)
    assertTrue(icon.d.startsWith("M") && icon.d.length > 500, "path data, not the comment")
    assertTrue(icon === keikoku(), "parsed once")
    assertNotNull(go.github.com.gogpu.gg.parseSVGPath(icon.d), "gg reads the path")
}

@Test
fun parseIconReadsViewBoxAndEveryPath() {
    val i = parseIcon("<svg viewBox=\"0 0 20 10\">\n<!-- <path d=\"M9 9Z\"/> -->\n<path d=\"M0 0H5V5Z\"/><path fill=\"red\" d=\"M6 0H9V5Z\"/></svg>", "t.svg")
    assertEquals("M0 0H5V5ZM6 0H9V5Z", i.d, "comments skipped, paths joined")
    assertEquals(20f, i.w)
    assertEquals(10f, i.h)
    assertFailsWith<IllegalStateException> { parseIcon("<svg><path d=\"M0 0Z\"/></svg>", "t.svg") }
    assertFailsWith<IllegalStateException> { parseIcon("<svg viewBox=\"5 0 20 10\"><path d=\"M0 0Z\"/></svg>", "t.svg") }
    assertFailsWith<IllegalStateException> { parseIcon("<svg viewBox=\"0 0 20 10\"></svg>", "t.svg") }
}

@Test
fun iconBoxKeepsTheAspectCentredOnWholePixels() {
    val icon = Icon("t", "M0 0Z", 2000f, 1000f)
    assertEquals(Area(35f, 22f, 60f, 30f), iconBox(icon, Area(10f, 6f, 110f, 61f), 30f), "centre 36.5 - 15 rounds to 22")
    assertEquals(Area(41f, 30f, 48f, 24f), iconBox(icon, Area(10f, 6f, 110f, 72f), 24.3f))
}

@Test
fun hexClusterRingsAndCentres() {
    assertEquals(0, hexRings(1))
    assertEquals(1, hexRings(7))
    assertEquals(2, hexRings(8))
    assertEquals(2, hexRings(19))
    val c = hexClusterCenters(7, 100f, 100f, 10f)
    assertEquals(14, c.size)
    assertEquals(100f, c[0])
    assertEquals(100f, c[1])
    // Ring 1 cells are all one hex distance away: sqrt(3) * r.
    for (i in 1 until 7) {
        val dx = c[2 * i] - 100f
        val dy = c[2 * i + 1] - 100f
        val d = dx * dx + dy * dy
        assertTrue(d > 299f && d < 301f, "cell $i at distance^2 $d")
    }
}

@Test
fun chamferHasEightCorners() {
    val pts = chamferPoints(Area(0f, 0f, 100f, 50f), 10f)
    assertEquals(16, pts.size)
    assertEquals(10f, pts[0])
    assertEquals(0f, pts[1])
}

@Test
fun findZoneTakesTheTopmostAndModalBlocksBelow() {
    var hit = ""
    val zones = mutableListOf(
        Zone(Area(0f, 0f, 100f, 100f), { hit = "below" }, null, null, null, false),
        Zone(Area(0f, 0f, 50f, 50f), { hit = "top" }, null, null, null, false),
    )
    findZone(zones, 10f, 10f) { it.onClick != null }?.onClick?.invoke()
    assertEquals("top", hit)
    zones.add(Zone(Area(60f, 60f, 40f, 40f), null, null, null, null, true))
    assertNull(findZone(zones, 70f, 70f) { it.onClick != null }, "a modal layer swallows what is under it")
    findZone(zones, 55f, 10f) { it.onClick != null }?.onClick?.invoke()
    assertEquals("below", hit)
}
