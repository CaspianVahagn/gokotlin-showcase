package ui

/** A place on the canvas: `x in area` for the mouse. */
value class Area(val x: Double, val y: Double, val width: Double, val height: Double) {
    val right: Double get() = x + width
    val middle: Double get() = x + width / 2.0
    operator fun contains(p: Point) = p.x in x..right && p.y in y..y + height
}

value class Point(val x: Double, val y: Double)

/** Something on the panel that the mouse can press. */
interface Widget {
    val area: Area
    fun draw(pen: Pen)

    /** The button went down on it, or it moved with the button down after that. */
    fun drag(p: Point)

    /** The button went down on it. */
    fun press(p: Point) = drag(p)
}

/** A number between [from] and [to] on a line. */
class Slider(
    private val name: String, override val area: Area, private val from: Double, private val to: Double, private val color: Int,
    private val get: () -> Double, private val set: (Double) -> Unit, private val show: (Double) -> String,
) : Widget {
    private val left = area.x + KNOB
    private val length = area.width - 2.0 * KNOB

    /** The nearest value to a place of the mouse; the middle and the ends are easy to hit. */
    fun valueAt(x: Double): Double {
        val share = ((x - left) / length).coerceIn(0.0, 1.0)
        val snapped = if (share in 0.48..0.52) 0.5 else share
        return from + (to - from) * snapped
    }

    override fun drag(p: Point) = set(valueAt(p.x))

    override fun draw(pen: Pen) {
        val value = get()
        val line = area.y + area.height - 12.0
        val at = left + length * (value - from) / (to - from)
        pen.text(name, area.x, area.y + 14.0, INK)
        pen.text(show(value), area.right, area.y + 14.0, INK, share = 1.0)
        pen.box(Area(left, line - 2.0, length, 4.0), GROOVE, round = 2.0)
        pen.dot(at, line, KNOB, color)
    }
}

/** A word to press; [lit] says whether it is on. */
class Button(override val area: Area, private val name: () -> String, private val lit: () -> Boolean, private val act: () -> Unit) : Widget {
    override fun press(p: Point) = act()
    override fun drag(p: Point) {}

    override fun draw(pen: Pen) {
        pen.box(area, if (lit()) ACCENT else GROOVE, round = 6.0)
        pen.text(name(), area.middle, area.y + area.height / 2.0 + 5.0, if (lit()) 0x10131A else INK, share = 0.5, bold = lit())
    }
}

private const val KNOB = 8.0
const val INK = 0xE6E9F0
const val QUIET = 0x98A1B3
const val GROOVE = 0x343B4B
const val ACCENT = 0xF0B94A
const val PANEL = 0x1D222D
