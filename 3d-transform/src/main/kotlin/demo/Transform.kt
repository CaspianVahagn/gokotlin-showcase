package demo

import render.Raster
import shapes.rgb
import space.*
import ui.*
import kotlin.math.abs
import go.github.com.gogpu.gpucontext.Key
import go.github.com.gogpu.gpucontext.Key1
import go.github.com.gogpu.gpucontext.Key2
import go.github.com.gogpu.gpucontext.Key3
import go.github.com.gogpu.gpucontext.Key4
import go.github.com.gogpu.gpucontext.KeyEscape
import go.github.com.gogpu.gpucontext.KeyQ
import go.github.com.gogpu.gpucontext.KeySpace

/** The panel with the sliders and the numbers on the left, the picture of the [model] on the right. */
class Transform(val model: Model) : Screen {
    override val title = "3d-transform"
    override val width = 1100
    override val height = 680

    private val widgets = mutableListOf<Widget>()
    private var held: Widget? = null
    private var raster = Raster(width - SIDE, height, PAPER)
    private var drawn: Any = Unit

    init {
        for ((n, show) in Show.entries.withIndex()) {
            widgets += Button(Area(PAD + n % 2 * 136.0, 58.0 + n / 2 * 40.0, 128.0, 32.0), { show.title }, { model.show == show }) { model.show = show }
        }
        widgets += slider("axis x", 0, -1.0, 1.0, 0xE5484D, { model.axis.x }, { model.axis = Vec3(it, model.axis.y, model.axis.z) }) { "%.2f".format(it) }
        widgets += slider("axis y", 1, -1.0, 1.0, 0x46A758, { model.axis.y }, { model.axis = Vec3(model.axis.x, it, model.axis.z) }) { "%.2f".format(it) }
        widgets += slider("axis z", 2, -1.0, 1.0, 0x3E8BFF, { model.axis.z }, { model.axis = Vec3(model.axis.x, model.axis.y, it) }) { "%.2f".format(it) }
        widgets += slider("angle", 3, 0.0, 360.0, ACCENT, { model.angle }, {
            model.angle = it
            model.turning = false
        }) { "%.0f°".format(it) }
        widgets += Button(Area(PAD, 370.0, 264.0, 32.0), { if (model.turning) "Turning" else "Turn" }, { model.turning }) { model.turning = !model.turning }
    }

    private fun slider(name: String, row: Int, from: Double, to: Double, color: Int, get: () -> Double, set: (Double) -> Unit, show: (Double) -> String) =
        Slider(name, Area(PAD, 152.0 + row * 52.0, 264.0, 42.0), from, to, color, get, set, show)

    override fun draw(pen: Pen, width: Int, height: Int, seconds: Double) {
        model.tick(seconds)
        // The panel keeps its size, the picture takes the rest.
        val columns = maxOf(width - SIDE, 1)
        if (raster.width != columns || raster.height != height) raster = Raster(columns, height, PAPER)
        redraw()
        pen.picture(raster.picture, SIDE.toDouble())
        pen.box(Area(0.0, 0.0, SIDE.toDouble(), height.toDouble()), PANEL)
        pen.text(title, PAD, 36.0, INK, size = 20.0, bold = true)
        for (widget in widgets) widget.draw(pen)
        numbers(pen, model.shown)
    }

    /** Draws the bodies, unless nothing has moved. */
    private fun redraw() {
        val now = listOf(model.show, model.shown, model.axis, raster.width, raster.height)
        if (now == drawn) return
        drawn = now
        raster.draw(model.bodies())
    }

    private fun numbers(pen: Pen, q: Quaternion) {
        pen.text("q = w + xi + yj + zk", PAD, 440.0, QUIET)
        val rows = listOf("w" to q.w, "x" to q.x, "y" to q.y, "z" to q.z)
        for ((n, row) in rows.withIndex()) {
            val (name, value) = row
            pen.text(name, PAD, 466.0 + n * 22.0, INK, size = 16.0)
            pen.text("%+.4f".format(clean(value)), PAD + 110.0, 466.0 + n * 22.0, INK, size = 16.0, share = 1.0)
        }
        pen.text("|q| = " + "%.4f".format(q.length), PAD + 140.0, 466.0, QUIET)
        val axis = if (model.axis.length < 1e-3) "no axis, no rotation" else "white: the axis"
        pen.text(axis, PAD + 140.0, 488.0, QUIET)
        pen.text("red, green, blue:", PAD + 140.0, 510.0, QUIET)
        pen.text("x, y, z of the object", PAD + 140.0, 532.0, QUIET)
        pen.text("v' = q v q*", PAD, 570.0, QUIET)
        for ((n, v) in listOf(Vec3.RIGHT, Vec3.UP, Vec3.FRONT).withIndex()) {
            val to = v rotatedBy q
            pen.text("xyz"[n] + "  to  " + "%+.2f  %+.2f  %+.2f".format(clean(to.x), clean(to.y), clean(to.z)), PAD, 592.0 + n * 20.0, INK)
        }
        pen.text("1 2 3 4 object, space turn, esc quit", PAD, 662.0, QUIET, size = 12.0)
    }

    override fun press(p: Point) {
        held = widgets.firstOrNull { p in it.area }
        held?.press(p)
    }

    override fun move(p: Point) { held?.drag(p) }
    override fun release() { held = null }

    override fun key(key: Key): Boolean {
        when (key) {
            Key1 -> model.show = Show.CUBE
            Key2 -> model.show = Show.PYRAMID
            Key3 -> model.show = Show.TEAPOT
            Key4 -> model.show = Show.ALL
            KeySpace -> model.turning = !model.turning
            KeyEscape, KeyQ -> return false
        }
        return true
    }
}

/** No `-0.00`. */
private fun clean(x: Double) = if (abs(x) < 5e-5) 0.0 else x

private const val SIDE = 296
private const val PAD = 16.0
private val PAPER = rgb(0x12151C)
