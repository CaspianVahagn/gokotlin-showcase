package eva.hud

import kotlin.test.*

// Layout is a pure function from the element tree to boxes: these tests build trees with the
// markup DSL and check the boxes.

private fun root(block: Ui.() -> Unit, w: Float = 1000f, h: Float = 500f): Node {
    val nodes = ui(block)
    val n = single(nodes)
    layout(n, Area(0f, 0f, w, h))
    return n
}

private fun kids(n: Node): List<Node> = when (n) {
    is FlexNode -> n.children
    is StackNode -> n.children
    is GridNode -> n.children
    is FlowNode -> n.children
    else -> emptyList()
}

@Test
fun growWeightsShareTheRow() {
    val r = root({ row(gap(10)) { box(grow(1)) {}; box(grow(3)) {} } }, 410f, 100f)
    val k = kids(r)
    assertEquals(Area(0f, 0f, 100f, 100f), k[0].area)
    assertEquals(Area(110f, 0f, 300f, 100f), k[1].area)
}

@Test
fun fixedWidthsComeFirstAndTheRestGrows() {
    val r = root({ row { box(w(200)) {}; box {}; box(w(100)) {} } }, 1000f, 50f)
    val k = kids(r)
    assertEquals(200f, k[0].area.w)
    assertEquals(700f, k[1].area.w)
    assertEquals(Area(900f, 0f, 100f, 50f), k[2].area)
}

@Test
fun fixedSizesThatDoNotFitAreScaledDown() {
    val r = root({ row { box(w(300)) {}; box(w(100)) {}; box(grow) {} } }, 200f, 50f)
    val k = kids(r)
    assertEquals(150f, k[0].area.w)
    assertEquals(50f, k[1].area.w)
    assertEquals(0f, k[2].area.w)
}

@Test
fun minimumSizeWinsOverTheWeightShare() {
    val r = root({ row { box(grow(1), minW(300)) {}; box(grow(1)) {} } }, 400f, 10f)
    val k = kids(r)
    assertEquals(300f, k[0].area.w)
    assertEquals(100f, k[1].area.w)
}

@Test
fun paddingShrinksTheContentAndGapsSeparateChildren() {
    val r = root({ col(p(10), gap(4)) { box(h(20)) {}; box(h(30)) {} } }, 200f, 200f)
    val k = kids(r)
    assertEquals(Area(10f, 10f, 180f, 20f), k[0].area)
    assertEquals(Area(10f, 34f, 180f, 30f), k[1].area)
}

@Test
fun justifyPlacesTheLeftoverSpace() {
    val end = root({ row(justifyEnd) { box(w(100)) {} } }, 500f, 10f)
    assertEquals(400f, kids(end)[0].area.x)
    val center = root({ row(justifyCenter) { box(w(100)) {} } }, 500f, 10f)
    assertEquals(200f, kids(center)[0].area.x)
    val between = root({ row(justifyBetween) { box(w(100)) {}; box(w(100)) {}; box(w(100)) {} } }, 500f, 10f)
    assertEquals(listOf(0f, 200f, 400f), kids(between).map { it.area.x })
    val evenly = root({ row(justifyEvenly) { box(w(100)) {}; box(w(100)) {} } }, 500f, 10f)
    assertEquals(listOf(100f, 300f), kids(evenly).map { it.area.x })
}

@Test
fun itemsCenterPlacesTheCrossSize() {
    val r = root({ row(itemsCenter) { box(w(10), h(20)) {} } }, 100f, 100f)
    assertEquals(Area(0f, 40f, 10f, 20f), kids(r)[0].area)
    val s = root({ row { box(w(10)) {} } }, 100f, 100f)
    assertEquals(100f, kids(s)[0].area.h, "items-stretch is the default")
}

@Test
fun textHasAnIntrinsicSize() {
    // As wide as the font draws it, 1.3 em tall.
    val w = textWidth("ABCD", 10f)
    val r = root({ row { text("ABCD", fontSize(10)); box {} } }, 100f, 50f)
    assertEquals(w, kids(r)[0].area.w)
    assertEquals(100f - w, kids(r)[1].area.w)
    val c = root({ col { text("x", fontSize(10)); box {} } }, 100f, 50f)
    assertEquals(13f, kids(c)[0].area.h)
}

@Test
fun gridPlacesCellsRowByRowWithSpans() {
    val r = root({ grid(gridCols(3), gap(10)) { box(colSpan(2)) {}; box {}; box {} } }, 320f, 210f)
    r as GridNode
    assertEquals(3, r.columns)
    val k = kids(r)
    assertEquals(Area(0f, 0f, 210f, 100f), k[0].area)
    assertEquals(Area(220f, 0f, 100f, 100f), k[1].area)
    assertEquals(Area(0f, 110f, 100f, 100f), k[2].area)
}

@Test
fun aSpanNeverWrapsAndIsCutToTheGrid() {
    val g = ui { grid(gridCols(3)) { box {}; box {}; box(colSpan(2)) {}; box(colSpan(5)) {} } }[0] as GridNode
    val plan = planGrid(g, 300f)
    assertEquals(listOf(0, 0, 1, 2), plan.row.toList())
    assertEquals(listOf(0, 1, 0, 0), plan.col.toList())
    assertEquals(listOf(1, 1, 2, 3), plan.span.toList())
    assertEquals(3, plan.rows)
}

@Test
fun gridColumnsFollowTheWidthBreakpoint() {
    val g = ui { grid(gridCols(byWidth(narrow = 4, wide = 8, breakpoint = 900))) { repeat(8) { box {} } } }[0] as GridNode
    assertEquals(4, planGrid(g, 899f).columns)
    assertEquals(8, planGrid(g, 900f).columns)
    val fit = ui { grid(gridCols(autoFit(50))) { box {} } }[0] as GridNode
    assertEquals(3, planGrid(fit, 170f).columns)
    assertEquals(1, planGrid(fit, 20f).columns, "never fewer than one column")
}

@Test
fun gridRowsOfTextTakeTheirHeightOthersShareTheRest() {
    val r = root({ col { grid(gridCols(2), gap(5)) { text("a", fontSize(10)); text("b", fontSize(20)) }; box {} } }, 100f, 200f)
    val g = kids(r)[0]
    assertEquals(26f, g.area.h, "the taller text of the row: 20 * 1.3")
    assertEquals(174f, kids(r)[1].area.h)
}

@Test
fun flowIsARowWhenWideAndAColumnWhenNarrow() {
    val wide = root({ flow(600) { box {}; box {} } }, 800f, 100f) as FlowNode
    assertTrue(wide.horizontal)
    assertEquals(400f, kids(wide)[1].area.x)
    val narrow = root({ flow(600) { box {}; box {} } }, 500f, 100f) as FlowNode
    assertFalse(narrow.horizontal)
    assertEquals(50f, kids(narrow)[1].area.y)
}

@Test
fun listBuildsOnlyTheVisibleRows() {
    var seen = -1
    val items = (0 until 100).toList()
    val r = root({ list(items, 20, 95, onVisible = { seen = it }) { item, _ -> text(item.toString()) } }, 100f, 105f) as ListNode
    assertEquals(5, r.visible)
    assertEquals(5, seen)
    assertEquals(5, r.rows.size, "first is clamped so the last page is full")
    assertEquals("95", ((r.rows[0]) as TextNode).text)
    assertEquals(Area(0f, 80f, 100f, 20f), r.rows[4].area)
}

@Test
fun splitHonoursRatioAndMinimums() {
    val r = root({ split(0.5f, {}, minFirst = 100, minSecond = 300, first = { box {} }, second = { box {} }) }, 508f, 50f)
    r as SplitNode
    assertEquals(200f, r.first.area.w, "half of 500 is 250, but the second pane needs 300")
    assertEquals(Area(200f, 0f, SPLIT_GAP, 50f), r.divider)
    assertEquals(300f, r.second.area.w)
    assertEquals(0.3f, splitRatioAt(r, 154f, 0f), "the divider's centre follows the pointer")
    assertEquals(0.4f, splitRatioAt(r, 10000f, 0f), "dragging stops where the second pane hits its minimum")
}

@Test
fun anEmptySplitPaneGivesTheOtherAllTheSpace() {
    val r = root({ split(0.3f, {}, first = { box {} }, second = {}) }, 400f, 50f)
    assertTrue(r is StackNode)
    assertEquals(400f, kids(r)[0].area.w)
}

@Test
fun boxStacksAndItemsCenterCentresBothAxes() {
    val r = root({ box(itemsCenter) { box {}; box(w(100), h(40)) {} } }, 300f, 200f)
    assertEquals(Area(0f, 0f, 300f, 200f), kids(r)[0].area)
    assertEquals(Area(100f, 80f, 100f, 40f), kids(r)[1].area)
}

@Test
fun edgesAreWholePixels() {
    val r = root({ row { box {}; box {}; box {} } }, 100f, 10f)
    for (k in kids(r)) {
        assertEquals(roundF(k.area.x), k.area.x)
        assertEquals(roundF(k.area.right), k.area.right)
    }
    assertEquals(100f, kids(r)[2].area.right)
}

@Test
fun viewsSeeTheViewportForBreakpoints() {
    var seen = Area.ZERO
    val u = Ui(Area(0f, 0f, 1024f, 700f))
    u.row { col { seen = viewport } }
    assertEquals(Area(0f, 0f, 1024f, 700f), seen, "nested blocks get the same viewport")
    assertFalse(u.wide(1150))
    assertTrue(u.wide(1024))
    assertTrue(u.tall(700))
    assertTrue(Ui().wide(5000), "unknown size counts as wide")
}
