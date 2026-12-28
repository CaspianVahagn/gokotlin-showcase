package eva.hud

import eva.theme.Palette
import eva.theme.Rgb
import eva.theme.Role
import eva.theme.color

/** An input region recorded while drawing; the host hit-tests the zones of the last frame, topmost first. */
class Zone(
    val area: Area,
    val onClick: (() -> Unit)?,
    val onWheel: ((Float) -> Unit)?,
    val tooltip: (() -> List<String>)?,
    val onDrag: ((Float, Float) -> Unit)?,
    val modal: Boolean,
)

/** A text drawn in the last frame, for copying the text under the pointer (Ctrl+C); [order] is the zone count when it was drawn (a modal zone added later hides it). */
class TextZone(val area: Area, val text: String, val order: Int)

/**
 * Per-frame drawing state shared by every [Draw]. The pointer is only read through [hovered] and
 * [pointerX], which record what this frame's picture depends on, so the host can tell whether a
 * mouse move changes the picture (see [HudHost.pointerMoved]).
 */
class HudFrame(val painter: Painter, val colors: Palette, val time: Double, private val mouseX: Float, private val mouseY: Float, val hasMouse: Boolean) {
    val zones = mutableListOf<Zone>()
    val texts = mutableListOf<TextZone>()

    /** Areas whose hovered state this frame shows (hover styles, highlights): moving across one of their edges changes the picture. */
    val hoverEdges = mutableListOf<Area>()

    /** Areas inside which this frame follows the exact pointer position (a cursor line): any move in or into one changes the picture. */
    val pointerAreas = mutableListOf<Area>()

    fun hovered(a: Area): Boolean {
        hoverEdges.add(a)
        return hasMouse && a.contains(mouseX, mouseY)
    }

    /** The pointer's x, for drawing inside [a] that follows it. */
    fun pointerX(a: Area): Float {
        pointerAreas.add(a)
        return mouseX
    }

    /** The topmost zone at ([x], [y]) that [wanted] accepts; a modal zone hides everything below it. */
    fun zoneAt(x: Float, y: Float, wanted: (Zone) -> Boolean): Zone? = findZone(zones, x, y, wanted)
}

fun findZone(zones: List<Zone>, x: Float, y: Float, wanted: (Zone) -> Boolean): Zone? {
    var i = zones.size - 1
    while (i >= 0) {
        val z = zones[i]
        if (z.area.contains(x, y)) {
            if (wanted(z)) return z
            if (z.modal) return null
        }
        i--
    }
    return null
}

/** The receiver of a `canvas { }` block: its box, the palette, the painter, and input zones. */
@HudDsl
class Draw(val frame: HudFrame, val area: Area) {
    val p: Painter get() = frame.painter
    val colors: Palette get() = frame.colors
    val time: Double get() = frame.time

    fun color(role: Role): Rgb = colors.color(role)

    fun hovered(a: Area = area): Boolean = frame.hovered(a)

    /** Records an input region inside this canvas (a bar, a tile, a table header cell). */
    fun zone(
        a: Area,
        onClick: (() -> Unit)? = null,
        onWheel: ((Float) -> Unit)? = null,
        tooltip: (() -> List<String>)? = null,
    ) {
        frame.zones.add(Zone(a, onClick, onWheel, tooltip, null, false))
    }

    /** Makes [text] (drawn in [a] by this canvas) copyable with Ctrl+C while the pointer is over [a]. */
    fun copyable(a: Area, text: String) {
        frame.texts.add(TextZone(a, text, frame.zones.size))
    }
}

/** Draws [node] and its subtree, recording zones. */
fun drawNode(node: Node, f: HudFrame) {
    val hov = node.spec.hover.isNotEmpty() && f.hovered(node.area)
    val spec = if (hov) node.spec.with(node.spec.hover) else node.spec
    val a = node.area
    val ev = node.events
    if (ev != null && ev.modal) f.zones.add(Zone(a, ev.onClick, ev.onWheel, ev.tooltip, ev.onDrag, true))
    val bgRole = spec.bg
    if (bgRole != null) {
        val c = f.colors.color(bgRole).alpha(spec.bgAlpha)
        if (spec.chamfer > 0f) f.painter.fillPolygon(chamferPoints(a, spec.chamfer), c) else f.painter.fillRect(a, c)
    }
    val frameColor = f.colors.color(spec.border ?: Role.Frame)
    if (spec.chamfer > 0f) {
        f.painter.strokePolygon(chamferPoints(a.inset(0.5f), spec.chamfer), frameColor, spec.borderPx)
    } else if (spec.brackets > 0f) {
        f.painter.cornerBrackets(a, spec.brackets, frameColor, spec.borderPx)
    } else if (spec.border != null) {
        f.painter.strokeRect(a.inset(0.5f), frameColor, spec.borderPx)
    }
    if (ev != null && !ev.modal && !ev.isEmpty) f.zones.add(Zone(a, ev.onClick, ev.onWheel, ev.tooltip, ev.onDrag, false))
    when (node) {
        is FlexNode -> for (ch in node.children) drawNode(ch, f)
        is FlowNode -> for (ch in node.children) drawNode(ch, f)
        is StackNode -> for (ch in node.children) drawNode(ch, f)
        is GridNode -> for (ch in node.children) drawNode(ch, f)
        is ListNode -> for (ch in node.rows) drawNode(ch, f)
        is TextNode -> {
            val c = f.colors.color(spec.fg ?: Role.Text).alpha(spec.fgAlpha)
            val box = node.content
            f.texts.add(TextZone(a, node.text, f.zones.size))
            f.painter.text(fitText(node.text, box.w + 1f, spec.fontSize, spec.bold), box, spec.fontSize, c, spec.align, spec.bold)
        }
        is CanvasNode -> {
            val d = Draw(f, node.content)
            f.painter.pushClip(a)
            d.(node.draw)()
            f.painter.popClip()
        }
        is SplitNode -> {
            drawNode(node.first, f)
            drawNode(node.second, f)
            drawDivider(node, f)
        }
    }
}

private fun drawDivider(node: SplitNode, f: HudFrame) {
    val d = node.divider
    val hot = f.hovered(d)
    val c = if (hot) f.colors.accent else f.colors.frame.alpha(0.45)
    if (node.horizontal) {
        val x = roundF(d.cx) + 0.5f
        f.painter.line(x, d.y + 12f, x, d.bottom - 12f, c, 1f)
        for (k in -1..1) f.painter.fillRect(Area(x - 2f, d.cy + k * 6f - 1f, 4f, 2f), c)
    } else {
        val y = roundF(d.cy) + 0.5f
        f.painter.line(d.x + 12f, y, d.right - 12f, y, c, 1f)
        for (k in -1..1) f.painter.fillRect(Area(d.cx + k * 6f - 1f, y - 2f, 2f, 4f), c)
    }
    val onRatio = node.onRatio
    f.zones.add(Zone(d, null, null, { listOf("SPLIT // DRAG TO RESIZE") }, { x, y -> onRatio(splitRatioAt(node, x, y)) }, false))
}
