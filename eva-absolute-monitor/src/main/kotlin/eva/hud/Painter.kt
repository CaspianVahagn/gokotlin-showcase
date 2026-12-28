package eva.hud

import eva.theme.Rgb
import go.github.com.gogpu.gg.text.Face

enum class TextAlign { LEFT, CENTER, RIGHT }

/**
 * The drawing surface of the HUD. Widgets draw through this interface only, so they run
 * against the gogpu/ui canvas in the app ([CanvasPainter]) and against a recorder in tests.
 * Polygons are flat [FloatArray]s `x0, y0, x1, y1, ...`.
 */
interface Painter {
    fun fillRect(a: Area, c: Rgb)
    fun strokeRect(a: Area, c: Rgb, width: Float)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, c: Rgb, width: Float)
    fun fillPolygon(points: FloatArray, c: Rgb)

    /**
     * Strokes many segments (x1, y1, x2, y2 each, inside [a]) of one colour as ONE cached picture over the plain
     * [backdrop] colour (the area must be a flat fill of it): a static
     * pattern such as a grid is built once per [key] by [build] instead of thousands of line calls per frame.
     */
    fun strokeSegments(key: String, a: Area, backdrop: Rgb, c: Rgb, width: Float, build: () -> FloatArray) {
        val s = build()
        for (i in 0 until s.size / 4) line(s[4 * i], s[4 * i + 1], s[4 * i + 2], s[4 * i + 3], c, width)
    }

    /**
     * Draws [build] as one cached picture of [a], keyed by [key]: static content (a whole schematic board)
     * is rasterised once and then costs one image per frame. The key must change whenever the content
     * does. A painter without a cache (tests, the image painter itself) draws it directly.
     */
    fun layer(key: String, a: Area, build: (Painter) -> Unit) {
        build(this)
    }

    /** Builds the [layer] of [key] ahead of its first use, so that frame does not have to. */
    fun prepare(key: String, a: Area, build: (Painter) -> Unit) {}

    fun strokeCircle(cx: Float, cy: Float, r: Float, c: Rgb, width: Float)
    fun fillCircle(cx: Float, cy: Float, r: Float, c: Rgb)
    fun text(s: String, a: Area, size: Float, c: Rgb, align: TextAlign, bold: Boolean)

    /** Fills [icon] scaled into [a] (see [iconBox]), even-odd, in one colour. */
    fun fillIcon(icon: Icon, a: Area, c: Rgb)
    fun pushClip(a: Area)
    fun popClip()
}

/**
 * The glyph advances of the HUD font at one size and weight, as gg draws them: gg rounds every advance
 * of the hinted TrueType font to whole pixels (Overpass Mono: 6 px at 9 px, 7 at 12) and applies no
 * kerning, so a width is the sum over the characters.
 */
private class Advances(private val face: Face) {
    private val ascii = FloatArray(128)
    private val other = mutableMapOf<Int, Float>()

    init {
        for (i in 0 until 128) ascii[i] = -1f
    }

    fun of(c: Char): Float {
        val code = c.code
        if (code < 0x20) return 0f // gg skips control characters; the HUD draws no tabs
        if (code < 128) {
            var v = ascii[code]
            if (v < 0f) {
                v = face.advance(c.toString()).toFloat()
                ascii[code] = v
            }
            return v
        }
        return other.getOrPut(code) { face.advance(c.toString()).toFloat() }
    }
}

private val advanceMemo = mutableMapOf<Int, Advances>()

private fun advancesFor(size: Float, bold: Boolean): Advances {
    val key = (size * 64f).toInt() * 2 + (if (bold) 1 else 0)
    return advanceMemo.getOrPut(key) { Advances(hudFace(size, bold)) }
}

/** Width of [s] at [size] px in the HUD font, as gg draws it (whole pixels per character); layout needs no canvas. */
fun textWidth(s: String, size: Float, bold: Boolean = false): Float {
    val a = advancesFor(size, bold)
    var w = 0f
    for (c in s) w += a.of(c)
    return w
}

/**
 * How far a text is moved down in its box, in em, so capitals sit in the middle: the ui centres
 * ascent + descent, and Overpass Mono's descent (0.383 em) is deep for its cap height (0.700 em, ascent 0.883 em):
 * (0.700 - (0.883 - 0.383)) / 2.
 */
const val TEXT_DROP = 0.1f

/** Line height used for a text of font size [size]. */
fun lineHeight(size: Float): Float = size * 1.3f

/** Cuts [s] so it fits [width] at [size], ending with `…` when cut; empty when not even the ellipsis fits. */
fun fitText(s: String, width: Float, size: Float, bold: Boolean = false): String {
    if (width <= 0f || s.isEmpty()) return ""
    val a = advancesFor(size, bold)
    var total = 0f
    for (c in s) total += a.of(c)
    if (total <= width) return s
    val ell = a.of('…')
    if (ell > width) return ""
    val sb = StringBuilder()
    var w = 0f
    for (c in s) {
        val cw = a.of(c)
        if (w + cw + ell > width) break
        sb.append(c)
        w += cw
    }
    sb.append('…')
    return sb.toString()
}

/**
 * Splits [s] into lines no wider than [width] px at [size], breaking at spaces when possible; a word
 * wider than a line is cut where it reaches the edge.
 */
fun wrapText(s: String, width: Float, size: Float, bold: Boolean = false): List<String> {
    val a = advancesFor(size, bold)
    val space = a.of(' ')
    val out = mutableListOf<String>()
    var line = StringBuilder()
    var lineW = 0f
    var empty = true
    for (word in s.split(' ')) {
        var ww = 0f
        for (c in word) ww += a.of(c)
        if (!empty && lineW + space + ww > width) {
            out.add(line.toString())
            line = StringBuilder()
            lineW = 0f
            empty = true
        }
        if (ww > width) {
            // A word wider than a line: cut it into pieces that fit.
            for (c in word) {
                val cw = a.of(c)
                if (!empty && lineW + cw > width) {
                    out.add(line.toString())
                    line = StringBuilder()
                    lineW = 0f
                }
                line.append(c)
                lineW += cw
                empty = false
            }
            continue
        }
        if (!empty) {
            line.append(' ')
            lineW += space
        }
        line.append(word)
        lineW += ww
        empty = false
    }
    if (!empty || out.isEmpty()) out.add(line.toString())
    return out
}

/** Outline of a closed polygon, one line per edge. */
fun Painter.strokePolygon(points: FloatArray, c: Rgb, width: Float) {
    val n = points.size / 2
    if (n < 2) return
    for (i in 0 until n) {
        val j = (i + 1) % n
        line(points[2 * i], points[2 * i + 1], points[2 * j], points[2 * j + 1], c, width)
    }
}
