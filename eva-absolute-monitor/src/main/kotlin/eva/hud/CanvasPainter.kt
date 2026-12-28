package eva.hud

import eva.theme.Rgb
import go.github.com.gogpu.ui.geometry.Rect
import go.github.com.gogpu.ui.geometry.newRect
import go.github.com.gogpu.ui.geometry.Point
import go.github.com.gogpu.ui.geometry.pt
import go.github.com.gogpu.ui.widget.Canvas
import go.github.com.gogpu.ui.widget.Color
import go.github.com.gogpu.ui.widget.SVGFiller
import go.github.com.gogpu.ui.widget.StyledTextDrawer
import go.github.com.gogpu.ui.widget.TextStyle
import go.github.com.gogpu.ui.widget.rgba8
import go.github.com.gogpu.ui.widget.TextAlignLeft
import go.github.com.gogpu.ui.widget.TextAlignCenter
import go.github.com.gogpu.ui.widget.TextAlignRight
import go.github.com.gogpu.ui.plugin.newDefaultPluginContext
import go.github.com.gogpu.gg.newContext
import go.github.com.gogpu.gg.RasterizerAnalytic
import go.github.com.gogpu.gg.TextModeBitmap

const val FONT_REGULAR = "OverpassMono"
const val FONT_BOLD = "OverpassMonoBold"

private var fontsRegistered = false

/**
 * Registers the embedded HUD font ([hudFontRegular], [hudFontBold]) with the ui font
 * registry, once. The plugin asset loader registers one weight per family, so bold is its own family.
 * No system font is looked up: what the HUD draws is the same on every machine.
 */
fun registerHudFonts() {
    if (fontsRegistered) return
    fontsRegistered = true
    val assets = newDefaultPluginContext().assets
    assets.loadFont(FONT_REGULAR, hudFontRegular)
    assets.loadFont(FONT_BOLD, hudFontBold)
}

fun Rgb.toColor(): Color = rgba8(r.toUByte(), g.toUByte(), b.toUByte(), a.toUByte())

/**
 * [Painter] over a gogpu/ui [Canvas]. Polygons go through the canvas's optional [SVGFiller]
 * (the plain Canvas interface has no path fill): the path is written relative to its bounding
 * box, so equal shapes at different places are the same string, and the same string object
 * (memoised here) hits the ui's rasterised-icon cache on the scene canvas of a window.
 */
class CanvasPainter(private val canvas: Canvas) : Painter {
    private val svg: SVGFiller? = canvas as? SVGFiller
    private val styled: StyledTextDrawer? = canvas as? StyledTextDrawer

    override fun fillRect(a: Area, c: Rgb) {
        if (a.isEmpty || c.a == 0) return
        DrawCounts.rects++
        canvas.drawRect(rect(a), c.toColor())
    }

    override fun strokeRect(a: Area, c: Rgb, width: Float) {
        if (a.isEmpty || c.a == 0) return
        canvas.strokeRect(rect(a), c.toColor(), width)
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, c: Rgb, width: Float) {
        if (c.a == 0) return
        DrawCounts.lines++
        if (x1 == x2 || y1 == y2) {
            // Axis-aligned: a plain rectangle (the canvas batches rectangles; every stroked line is its own GPU path).
            // The stroke covers [centre - w/2, centre + w/2]: every pixel row (column) it touches gets its coverage as alpha,
            // as the canvas's own anti-aliased line does.
            val vertical = x1 == x2
            val centre = roundF(if (vertical) x1 else y1) // the canvas snaps the end points to whole pixels
            val lo = centre - width / 2f
            val hi = centre + width / 2f
            val from = roundF(if (vertical) minF(y1, y2) else minF(x1, x2))
            val len = roundF(if (vertical) maxF(y1, y2) else maxF(x1, x2)) - from
            var cell = floorF(lo)
            while (cell < hi) {
                val cov = minF(cell + 1f, hi) - maxF(cell, lo)
                if (cov > 0.01f) {
                    val col = if (cov >= 0.99f) c else Rgb(c.r, c.g, c.b, (c.a * cov + 0.5f).toInt())
                    val r = if (vertical) Area(cell, from, 1f, len) else Area(from, cell, len, 1f)
                    if (!r.isEmpty) canvas.drawRect(rect(r), col.toColor())
                }
                cell += 1f
            }
            return
        }
        canvas.drawLine(pt(x1, y1), pt(x2, y2), c.toColor(), width)
    }

    override fun fillPolygon(points: FloatArray, c: Rgb) {
        val n = points.size / 2
        if (n < 3 || c.a == 0) return
        var minX = points[0]
        var minY = points[1]
        var maxX = points[0]
        var maxY = points[1]
        for (i in 1 until n) {
            minX = minF(minX, points[2 * i])
            maxX = maxF(maxX, points[2 * i])
            minY = minF(minY, points[2 * i + 1])
            maxY = maxF(maxY, points[2 * i + 1])
        }
        val ox = floorF(minX)
        val oy = floorF(minY)
        val w = maxF(1f, ceilF(maxX) - ox)
        val h = maxF(1f, ceilF(maxY) - oy)
        DrawCounts.polys++
        val filler = svg
        if (filler == null) {
            // No path fill on this canvas: approximate with the bounding box.
            canvas.drawRect(newRect(ox, oy, w, h), c.toColor())
            return
        }
        val path = memoPath(points, ox, oy)
        // The ui scales the path by min(w, h) / viewBox; viewBox = min(w, h) keeps it at 1:1.
        filler.fillSVGPath(path, minF(w, h), newRect(ox, oy, w, h), c.toColor())
    }

    override fun strokeSegments(key: String, a: Area, backdrop: Rgb, c: Rgb, width: Float, build: () -> FloatArray) {
        if (a.isEmpty || c.a == 0) return
        DrawCounts.polys++
        val memoKey = key + "|" + backdrop.toString() + "|" + c.toString()
        var img = gridMemo[memoKey]
        if (img == null) {
            // Drawn once on the CPU (the context must not pick the GPU accelerator: this is a plain pixmap) and then
            // blitted as one image: stroking thousands of lines is thousands of GPU paths per frame.
            val dc = newContext(ceilF(a.w).toInt(), ceilF(a.h).toInt())
            dc.setRasterizerMode(RasterizerAnalytic)
            // An opaque picture of the backdrop colour with the lines blended in: no alpha in the blit.
            dc.setRGB(backdrop.r / 255.0, backdrop.g / 255.0, backdrop.b / 255.0)
            dc.drawRectangle(0.0, 0.0, ceilF(a.w).toDouble(), ceilF(a.h).toDouble())
            dc.fill()
            val line = backdrop.mix(Rgb(c.r, c.g, c.b), c.a / 255.0)
            dc.setRGB(line.r / 255.0, line.g / 255.0, line.b / 255.0)
            dc.setLineWidth(width.toDouble())
            val s = build()
            for (i in 0 until s.size / 4) dc.drawLine((s[4 * i] - a.x).toDouble(), (s[4 * i + 1] - a.y).toDouble(), (s[4 * i + 2] - a.x).toDouble(), (s[4 * i + 3] - a.y).toDouble())
            dc.stroke()
            img = dc.image()!!
            if (gridMemo.size > 8) gridMemo.clear()
            gridMemo[memoKey] = img
        }
        canvas.drawImage(img, pt(a.x, a.y))
    }

    override fun layer(key: String, a: Area, build: (Painter) -> Unit) {
        if (a.isEmpty) return
        if (layersOff) {
            build(this)
            return
        }
        DrawCounts.polys++
        canvas.drawImage(picture(key, a, build), pt(a.x, a.y))
    }

    override fun prepare(key: String, a: Area, build: (Painter) -> Unit) {
        if (!a.isEmpty && !layersOff) picture(key, a, build)
    }

    /** The cached picture of [a] for [key], drawn by [build] the first time. */
    private fun picture(key: String, a: Area, build: (Painter) -> Unit): go.image.Image {
        var img = layerMemo[key]
        if (img == null) {
            // A CPU pixmap (no GPU accelerator: analytic rasteriser, bitmap text), drawn once, blitted every frame.
            val dc = newContext(ceilF(a.w).toInt(), ceilF(a.h).toInt())
            dc.setRasterizerMode(RasterizerAnalytic)
            dc.setTextMode(TextModeBitmap)
            build(ImagePainter(dc, a.x, a.y))
            img = dc.image()!!
            if (layerMemo.size >= 4) layerMemo.clear()
            layerMemo[key] = img
            DrawCounts.layerBuilds++
        }
        return img
    }

    override fun strokeCircle(cx: Float, cy: Float, r: Float, c: Rgb, width: Float) {
        if (r <= 0f || c.a == 0) return
        DrawCounts.circles++
        canvas.strokeCircle(pt(cx, cy), r, c.toColor(), width)
    }

    override fun fillCircle(cx: Float, cy: Float, r: Float, c: Rgb) {
        if (r <= 0f || c.a == 0) return
        DrawCounts.circles++
        canvas.drawCircle(pt(cx, cy), r, c.toColor())
    }

    override fun text(s: String, a: Area, size: Float, c: Rgb, align: TextAlign, bold: Boolean) {
        if (s.isEmpty() || c.a == 0) return
        DrawCounts.texts++
        val goAlign = when (align) {
            TextAlign.LEFT -> TextAlignLeft
            TextAlign.CENTER -> TextAlignCenter
            TextAlign.RIGHT -> TextAlignRight
        }
        val box = newRect(a.x, a.y + size * TEXT_DROP, a.w, a.h)
        val drawer = styled
        if (drawer == null) {
            canvas.drawText(s, box, size, c.toColor(), bold, goAlign)
            return
        }
        val style = TextStyle()
        style.fontFamily = if (bold) FONT_BOLD else FONT_REGULAR
        style.fontSize = size
        style.color = c.toColor()
        style.align = goAlign
        drawer.drawStyledText(s, box, style)
    }

    override fun fillIcon(icon: Icon, a: Area, c: Rgb) {
        if (c.a == 0 || a.isEmpty) return
        DrawCounts.polys++
        // Rasterised once per icon, size and colour on a small CPU pixmap (as [strokeSegments]) and blitted. Not the
        // ui's fillSVGPath: it drew the many-contour, curved 警告 path garbled in screenshots.
        val w = ceilF(a.w).toInt()
        val h = ceilF(a.h).toInt()
        val memoKey = icon.name + "|" + w.toString() + "x" + h.toString() + "|" + c.toString()
        var img = iconMemo[memoKey]
        if (img == null) {
            val dc = newContext(w, h)
            dc.setRasterizerMode(RasterizerAnalytic)
            ImagePainter(dc, a.x, a.y).fillIcon(icon, a, c)
            img = dc.image()!!
            if (iconMemo.size > 8) iconMemo.clear()
            iconMemo[memoKey] = img
        }
        canvas.drawImage(img, pt(a.x, a.y))
    }

    override fun pushClip(a: Area) {
        canvas.pushClip(rect(a))
    }

    override fun popClip() {
        canvas.popClip()
    }

    private fun rect(a: Area): Rect = newRect(a.x, a.y, a.w, a.h)
}

private val gridMemo = mutableMapOf<String, go.image.Image>()

private val layerMemo = mutableMapOf<String, go.image.Image>()

/**
 * Drops the cached grid pictures and layers. Called when the window changes size: their keys carry the
 * size, so the pictures of the old size (a full-window background is 4 MB at 1280x800) would otherwise
 * stay until the memo overflows.
 */
fun clearPaintCaches() {
    gridMemo.clear()
    layerMemo.clear()
    iconMemo.clear()
}

/** The cache sizes, for EVA_PERF. */
fun paintCacheText(): String {
    var px = 0L
    for (img in gridMemo.values) px += img.bounds().dx().toLong() * img.bounds().dy().toLong()
    for (img in layerMemo.values) px += img.bounds().dx().toLong() * img.bounds().dy().toLong()
    return "grids=" + gridMemo.size.toString() + " layers=" + layerMemo.size.toString() + " cachedMB=" + (px * 4L / 1048576L).toString()
}

/** EVA_NOLAYER=1 (debug): cached layers are drawn live every frame, to measure what the cache saves. */
private val layersOff: Boolean = go.os.getenv("EVA_NOLAYER") != ""

private val pathMemo = mutableMapOf<String, String>()

/** Rasterised icons by name, size and colour (two colours per icon: on and off). */
private val iconMemo = mutableMapOf<String, go.image.Image>()

/** The SVG path of [points] relative to ([ox], [oy]), as one shared string object per distinct shape. */
private fun memoPath(points: FloatArray, ox: Float, oy: Float): String {
    val sb = StringBuilder()
    val n = points.size / 2
    for (i in 0 until n) {
        sb.append(if (i == 0) "M" else "L")
        sb.append(coord(points[2 * i] - ox))
        sb.append(' ')
        sb.append(coord(points[2 * i + 1] - oy))
    }
    sb.append('Z')
    return sharedPath(sb.toString())
}

/** The one shared string object for the path text [key] (the ui's icon cache is keyed by the string's identity). */
private fun sharedPath(key: String): String {
    val known = pathMemo[key]
    if (known != null) return known
    if (pathMemo.size > 4096) pathMemo.clear()
    pathMemo[key] = key
    return key
}

/** A coordinate rounded to a quarter pixel, without exponent notation. */
fun coord(v: Float): String {
    val q = roundF(v * 4f).toInt()
    val neg = q < 0
    val a = if (neg) -q else q
    val whole = a / 4
    val frac = when (a % 4) {
        1 -> ".25"
        2 -> ".5"
        3 -> ".75"
        else -> ""
    }
    return (if (neg) "-" else "") + whole.toString() + frac
}

fun floorF(v: Float): Float {
    val t = v.toInt().toFloat()
    return if (t > v) t - 1f else t
}

fun ceilF(v: Float): Float {
    val t = v.toInt().toFloat()
    return if (t < v) t + 1f else t
}
