package physics.ui

import kotlin.math.max
import kotlin.math.min
import physics.engine.Vec2

/*
 * Panels of text over the scene:
 *
 *     panel(Corner.TOP_LEFT) {
 *         title("Pyramid")
 *         stat("shots", "3")
 *         bar("charge", 0.4)
 *     }
 *
 * A panel measures its rows and is as large as they need.
 */

enum class Corner(val right: Boolean, val bottom: Boolean) {
    TOP_LEFT(false, false), TOP_RIGHT(true, false), BOTTOM_LEFT(false, true), BOTTOM_RIGHT(true, true)
}

/** The colours of all panels. */
class Theme(val ink: Color, val quiet: Color, val accent: Color, val paper: Color)

private sealed class Row(val height: Double)
private class Title(val text: String) : Row(26.0)
private class Stat(val name: String, val value: String) : Row(20.0)
private class Bar(val share: Double) : Row(14.0)
private class Graph(val values: List<Double>, val top: Double) : Row(44.0)
private class Hint(val text: String) : Row(17.0)

private const val PAD = 14.0
private const val MARGIN = 16.0

@SceneDsl
class Panel(private val theme: Theme) {
    private val rows = mutableListOf<Row>()

    fun title(text: String) { rows.add(Title(text)) }
    fun stat(name: String, value: Any) { rows.add(Stat(name, value.toString())) }

    /** A bar filled to [share], 0 to 1. */
    fun bar(share: Double) { rows.add(Bar(max(0.0, min(share, 1.0)))) }

    /** [values] as a line from 0 to [top]; higher ones are cut off. */
    fun graph(values: List<Double>, top: Double) { rows.add(Graph(values, top)) }
    fun hint(text: String) { rows.add(Hint(text)) }

    internal fun draw(pen: Pen, corner: Corner, minWidth: Double) {
        val w = max(minWidth, rows.maxOf { widthOf(pen, it) }) + 2.0 * PAD
        val h = rows.sumOf { it.height } + 2.0 * PAD - 6.0
        val x = if (corner.right) pen.width - w - MARGIN else MARGIN
        var y = if (corner.bottom) pen.height - h - MARGIN else MARGIN
        pen.rect(x, y, w, h, fill = theme.paper, round = 10.0)
        y += PAD - 3.0
        for (r in rows) {
            val base = y + r.height - 7.0
            when (r) {
                is Title -> pen.text(r.text, x + PAD, base, theme.ink, size = 18.0, bold = true)
                is Stat -> {
                    pen.text(r.name, x + PAD, base, theme.quiet)
                    pen.text(r.value, x + w - PAD, base, theme.ink, align = Align.RIGHT, bold = true)
                }
                is Bar -> {
                    pen.rect(x + PAD, y + 3.0, w - 2.0 * PAD, 6.0, fill = theme.quiet.fade(0.3), round = 3.0)
                    if (r.share > 0.02) pen.rect(x + PAD, y + 3.0, (w - 2.0 * PAD) * r.share, 6.0, fill = theme.accent, round = 3.0)
                }
                is Graph -> {
                    val low = y + r.height - 8.0
                    val step = (w - 2.0 * PAD) / max(r.values.size - 1, 1)
                    pen.polyline(r.values.mapIndexed { i, v -> Vec2(x + PAD + i * step, low - min(v / r.top, 1.0) * (r.height - 12.0)) }, theme.accent, 1.5)
                }
                is Hint -> pen.text(r.text, x + PAD, base, theme.quiet, size = 12.0)
            }
            y += r.height
        }
    }

    private fun widthOf(pen: Pen, r: Row): Double = when (r) {
        is Title -> pen.textWidth(r.text, 18.0, true)
        is Stat -> pen.textWidth(r.name, 14.0) + 18.0 + pen.textWidth(r.value, 14.0, true)
        is Bar, is Graph -> 0.0
        is Hint -> pen.textWidth(r.text, 12.0)
    }
}

fun Pen.panel(corner: Corner, theme: Theme, minWidth: Double = 0.0, rows: Panel.() -> Unit) {
    Panel(theme).apply(rows).draw(this, corner, minWidth)
}
