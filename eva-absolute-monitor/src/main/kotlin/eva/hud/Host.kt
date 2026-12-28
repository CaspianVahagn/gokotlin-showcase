package eva.hud

import eva.theme.Palette
import gokotlin.GoEmbedded
import go.github.com.gogpu.ui.widget.AnimationScheduler
import go.github.com.gogpu.ui.widget.AnimationTicker
import go.github.com.gogpu.ui.widget.Canvas
import go.github.com.gogpu.ui.widget.Context
import go.github.com.gogpu.ui.widget.Widget
import go.github.com.gogpu.ui.widget.WidgetBase
import go.github.com.gogpu.ui.widget.newWidgetBase
import go.github.com.gogpu.ui.geometry.Constraints
import go.github.com.gogpu.ui.geometry.Size
import go.github.com.gogpu.ui.event.Event
import go.github.com.gogpu.ui.event.KeyEvent
import go.github.com.gogpu.ui.event.MouseEvent
import go.github.com.gogpu.ui.event.WheelEvent
import go.github.com.gogpu.ui.event.MouseMove
import go.github.com.gogpu.ui.event.MousePress
import go.github.com.gogpu.ui.event.MouseRelease
import go.github.com.gogpu.ui.event.MouseLeave
import go.github.com.gogpu.ui.event.MouseEnter
import go.github.com.gogpu.ui.event.ButtonRight
import go.github.com.gogpu.ui.event.ButtonX1
import go.github.com.gogpu.ui.event.KeyC
import go.time.now as timeNow
import go.os.getenv
import go.fmt.fprintln
import go.os.stderr

/** What a [HudHost] shows and how it reacts; implemented by the app. */
interface HudApp {
    /** The palette of this frame. */
    fun colors(): Palette

    /** The view of the current model (rebuilt on every frame that is drawn). */
    fun view(u: Ui)

    /** Background art behind the view. */
    fun drawBackground(f: HudFrame, a: Area)

    /** Advances eased values; returns true while something still moves (asks for another frame). */
    fun tick(dt: Double): Boolean

    /** A key press; true when handled. */
    fun onKey(e: KeyEvent): Boolean

    /** A right click or the mouse's back button: "go back" (a level up, close an overlay); true when handled. */
    fun onBack(): Boolean

    /**
     * The pointer moved to ([x], [y]) ([inside] false: it left the window); called before the frame that shows it.
     * True when model state the view shows changed (a highlight kept in the model): the frame must be redrawn.
     */
    fun onPointer(x: Float, y: Float, inside: Boolean): Boolean
}

/**
 * The root gogpu/ui widget of the window: a Kotlin class with an embedded `widget.WidgetBase`
 * (so the ui's bounds, dirty tracking and repaint-boundary methods are promoted to it) that
 * rebuilds the element tree from the model, lays it out, draws it with a [CanvasPainter] and
 * routes mouse and keys through the zones of the last frame.
 */
class HudHost(val app: HudApp) : Widget, AnimationTicker {
    @GoEmbedded
    var base: WidgetBase = newWidgetBase()

    private var width: Float = 1280f
    private var height: Float = 800f
    var mouseX: Float = -1f
    var mouseY: Float = -1f
    var hasMouse: Boolean = false
    private var zones: List<Zone> = emptyList()
    private var texts: List<TextZone> = emptyList()

    // What the last drawn frame showed of the pointer: its position and the areas the picture depends on.
    private var drawnX: Float = -1f
    private var drawnY: Float = -1f
    private var drawnInside: Boolean = false
    private var hoverEdges: List<Area> = emptyList()
    private var pointerAreas: List<Area> = emptyList()
    private var dragging: ((Float, Float) -> Unit)? = null
    private var animating: Boolean = false
    private var lastTime: Double = 0.0
    private val start = timeNow()
    val perf = FramePerf()

    /** Called from any goroutine after the model changed (a new sample); set by the app to the window's redraw request. */
    var redrawHook: () -> Unit = {}

    /** Marks the widget dirty and wakes the render loop. Safe from other goroutines (WidgetBase locks). */
    fun invalidate() {
        base.setNeedsRedraw(true)
        redrawHook()
    }

    override fun layout(ctx: Context, constraints: Constraints): Size {
        perf.layouts++
        val s = constraints.biggest()
        val changed = s.width != width || s.height != height
        if (changed) clearPaintCaches()
        width = s.width
        height = s.height
        return s
    }

    override fun draw(ctx: Context, canvas: Canvas) {
        perf.draws++
        val t = timeNow().sub(start).seconds()
        render(CanvasPainter(canvas), t)
        if (perf.stress) {
            base.setNeedsRedraw(true)
            ctx.invalidate()
        }
        if (animating) (ctx as? AnimationScheduler)?.scheduleAnimationFrame()
    }

    /** One frame: tick, view, layout, draw, tooltip. Also the screenshot path. */
    fun render(p: Painter, time: Double): HudFrame {
        val t0 = perf.now()
        DrawCounts.reset()
        val dt = if (lastTime == 0.0) 0.0 else clampD(time - lastTime, 0.0, 0.5)
        lastTime = time
        animating = app.tick(dt) || Clipboard.sinceMs() < TOAST_MS
        val colors = app.colors()
        val f = HudFrame(p, colors, time, mouseX, mouseY, hasMouse)
        val full = Area(0f, 0f, width, height)
        p.fillRect(full, colors.background)
        app.drawBackground(f, full)
        val u = Ui(full)
        app.view(u)
        val root = layoutRoot(u.nodes, full)
        val built = perf.now()
        drawNode(root, f)
        drawTooltip(f, full)
        drawToast(f, full)
        perf.frame(t0, built - t0, perf.now() - built)
        zones = f.zones.toList()
        texts = f.texts.toList()
        hoverEdges = f.hoverEdges.toList()
        pointerAreas = f.pointerAreas.toList()
        drawnX = mouseX
        drawnY = mouseY
        drawnInside = hasMouse
        return f
    }

    /** Sets the size used by [render] when no layout pass runs (screenshots). */
    fun resize(w: Float, h: Float) {
        width = w
        height = h
    }

    private fun drawTooltip(f: HudFrame, full: Area) {
        if (!hasMouse || dragging != null) return
        val z = f.zoneAt(mouseX, mouseY) { it.tooltip != null } ?: return
        val lines = z.tooltip!!()
        if (lines.isEmpty()) return
        val size = 11f
        var textW = 0f
        for (i in lines.indices) textW = maxF(textW, textWidth(lines[i], size, i == 0))
        val w = textW + 24f
        val lh = lineHeight(size)
        val h = lines.size * lh + 14f
        var x = mouseX + 16f
        var y = mouseY + 14f
        if (x + w > full.right - 4f) x = mouseX - w - 12f
        if (y + h > full.bottom - 4f) y = mouseY - h - 8f
        val box = Area(maxF(4f, x), maxF(4f, y), w, h).snapped()
        val c = f.colors
        f.painter.fillPolygon(chamferPoints(box, 6f), c.surface.alpha(0.94))
        f.painter.strokePolygon(chamferPoints(box.inset(0.5f), 6f), c.accent, 1f)
        f.painter.fillRect(Area(box.x + 6f, box.y - 2f, minF(40f, box.w / 3f), 2f), c.accent)
        for (i in lines.indices) {
            val col = if (i == 0) c.accent else c.text
            f.painter.text(lines[i], Area(box.x + 12f, box.y + 7f + i * lh, w - 20f, lh), size, col, TextAlign.LEFT, i == 0)
        }
    }

    /** "COPIED // ..." at the bottom for a moment after Ctrl+C or a copy button. */
    private fun drawToast(f: HudFrame, full: Area) {
        if (Clipboard.sinceMs() >= TOAST_MS) return
        val first = Clipboard.last.split("\n")[0]
        val msg = "COPIED TO CLIPBOARD // " + fitText(first, 560f, 11f, true)
        val w = textWidth(msg, 11f, true) + 28f
        val box = Area(roundF(full.cx - w / 2f), full.bottom - 58f, roundF(w), 26f)
        val c = f.colors
        f.painter.fillPolygon(chamferPoints(box, 6f), c.surface.alpha(0.96))
        f.painter.strokePolygon(chamferPoints(box.inset(0.5f), 6f), c.ok, 1f)
        f.painter.text(msg, box.inset(14f, 0f, 14f, 0f), 11f, c.ok, TextAlign.CENTER, true)
    }

    /** Copies the tooltip or the text under the pointer; false when there is nothing there. */
    fun copyAtPointer(): Boolean {
        if (!hasMouse) return false
        val t = copyTextAt(zones, texts, mouseX, mouseY) ?: return false
        Clipboard.copy(t)
        return true
    }

    override fun event(ctx: Context, e: Event): Boolean {
        val handled = handle(e)
        if (handled) {
            perf.handled++
            base.setNeedsRedraw(true)
            ctx.invalidate()
        }
        return handled
    }

    /** Input routing; returns true when the frame must be redrawn. Public for screenshot / test drivers. */
    fun handle(e: Event): Boolean {
        if (e is MouseEvent) {
            val x = e.position.x
            val y = e.position.y
            when (e.mouseType) {
                MouseMove, MouseEnter -> {
                    perf.mouseEvent()
                    return pointerMoved(x, y, true)
                }
                MouseLeave -> return pointerMoved(x, y, false)
                MousePress -> {
                    // The pointer state is refreshed even without a move (the geometry may have changed since).
                    val pointerChanged = pointerMoved(x, y, true) || app.onPointer(x, y, true)
                    if (e.button == ButtonRight || e.button == ButtonX1) return app.onBack() || pointerChanged
                    if (!e.isLeftButton()) return pointerChanged
                    val z = findZone(zones, x, y) { it.onClick != null || it.onDrag != null } ?: return pointerChanged
                    val drag = z.onDrag
                    if (drag != null) {
                        dragging = drag
                        return true
                    }
                    z.onClick!!()
                    return true
                }
                MouseRelease -> {
                    if (dragging != null) {
                        dragging = null
                        return true
                    }
                    return false
                }
                else -> return false
            }
        }
        if (e is WheelEvent) {
            val z = findZone(zones, e.position.x, e.position.y) { it.onWheel != null } ?: return false
            z.onWheel!!(e.delta.y)
            return true
        }
        if (e is KeyEvent) {
            if (!e.isPress() && !e.isRepeat()) return false
            // Ctrl+C copies the tooltip or the text under the pointer (before the app sees a plain 'c').
            if (e.modifiers().isCtrl() && (e.key == KeyC || e.rune == 'c' || e.rune == 'C')) return copyAtPointer()
            return app.onKey(e)
        }
        return false
    }

    /**
     * The pointer moved to ([x], [y]) or left the window ([inside] false). True when the picture changes
     * and a frame must be drawn: a drag, a highlight the app keeps in its model, or a difference to the
     * last drawn frame ([changesFrame]). Moves that change nothing on screen draw nothing.
     */
    fun pointerMoved(x: Float, y: Float, inside: Boolean): Boolean {
        val moved = inside != hasMouse || x != mouseX || y != mouseY
        mouseX = x
        mouseY = y
        hasMouse = inside
        if (!moved) return false
        val modelChanged = app.onPointer(x, y, inside)
        val drag = dragging
        if (drag != null) {
            if (inside) drag(x, y)
            return true
        }
        return modelChanged || changesFrame(x, y, inside)
    }

    /**
     * Whether the frame for the pointer at ([x], [y]) differs from the last drawn one: an area with a hover
     * look is entered or left, the pointer is in an area that follows it, or a tooltip is shown (it moves
     * with the pointer) before or after.
     */
    private fun changesFrame(x: Float, y: Float, inside: Boolean): Boolean {
        for (a in hoverEdges) if (over(a, drawnX, drawnY, drawnInside) != over(a, x, y, inside)) return true
        for (a in pointerAreas) if (over(a, drawnX, drawnY, drawnInside) || over(a, x, y, inside)) return true
        return tooltipAt(drawnX, drawnY, drawnInside) != null || tooltipAt(x, y, inside) != null
    }

    private fun over(a: Area, x: Float, y: Float, inside: Boolean): Boolean = inside && a.contains(x, y)

    private fun tooltipAt(x: Float, y: Float, inside: Boolean): Zone? = if (inside) findZone(zones, x, y) { it.tooltip != null } else null

    /** A click at ([x], [y]) through the zones of the last frame (screenshot mode and tests). */
    fun clickAt(x: Float, y: Float): Boolean {
        val z = findZone(zones, x, y) { it.onClick != null } ?: return false
        z.onClick!!()
        return true
    }

    override fun tickAnimation(ctx: Context) {
        perf.ticks++
        if (animating) base.setNeedsRedraw(true)
    }

    override fun children(): List<Widget> = emptyList()
}
