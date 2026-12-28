package physics.ui

import physics.engine.Bounds
import physics.engine.Vec2
import kotlin.math.floor
import kotlin.math.min
import go.github.com.gogpu.gg.Context
import go.github.com.gogpu.gg.text.Face
import go.github.com.gogpu.gg.text.newFontSource
import go.golang.org.x.image.font.gofont.gobold.ttf as boldFont
import go.golang.org.x.image.font.gofont.goregular.ttf as regularFont

@DslMarker
annotation class SceneDsl

value class Color(val rgb: Int, val alpha: Double = 1.0) {
    fun fade(a: Double) = Color(rgb, alpha * a)

    /** This colour with [t] (0 to 1) of [o] mixed in. */
    fun mix(o: Color, t: Double): Color {
        var out = 0
        for (shift in 0..2) {
            val a = (rgb shr (shift * 8)) and 0xFF
            val b = (o.rgb shr (shift * 8)) and 0xFF
            out = out or ((a + (b - a) * t).toInt() shl (shift * 8))
        }
        return Color(out, alpha)
    }

    companion object {
        val NONE = Color(0, 0.0)
    }
}

enum class Align(val share: Double) { LEFT(0.0), CENTER(0.5), RIGHT(1.0) }

/**
 * Draws on a gg context. Every shape takes a [Color] to fill and one for its outline, by name, so there is no
 * "current colour" to forget. Coordinates are pixels with y down; inside [camera] they are metres with y up.
 */
@SceneDsl
class Pen(val dc: Context, val width: Double, val height: Double) {
    /** Pixels per unit of length. */
    private var scale = 1.0
    private var oddLayer = false

    fun clear(c: Color) = rect(0.0, 0.0, width, height, fill = c)

    fun rect(x: Double, y: Double, w: Double, h: Double, fill: Color = Color.NONE, stroke: Color = Color.NONE, line: Double = 1.0, round: Double = 0.0) {
        if (round > 0.0) dc.drawRoundedRectangle(x, y, w, h, round) else dc.drawRectangle(x, y, w, h)
        paint(fill, stroke, line)
    }

    fun circle(x: Double, y: Double, r: Double, fill: Color = Color.NONE, stroke: Color = Color.NONE, line: Double = 1.0) {
        dc.drawCircle(x, y, r)
        paint(fill, stroke, line)
    }

    fun line(from: Vec2, to: Vec2, stroke: Color, line: Double = 1.0) {
        dc.moveTo(from.x, from.y)
        dc.lineTo(to.x, to.y)
        paint(Color.NONE, stroke, line)
    }

    /** A line through all of [points]. */
    fun polyline(points: List<Vec2>, stroke: Color, line: Double = 1.0) {
        if (points.isEmpty()) return
        dc.moveTo(points[0].x, points[0].y)
        for (p in points) dc.lineTo(p.x, p.y)
        paint(Color.NONE, stroke, line)
    }

    fun text(s: String, x: Double, y: Double, color: Color, size: Double = 14.0, align: Align = Align.LEFT, bold: Boolean = false) {
        use(color)
        dc.setFont(face(size, bold))
        val left = if (align == Align.LEFT) x else x - textWidth(s, size, bold) * align.share
        dc.drawString(s, floor(left + 0.5), floor(y + 0.5)) // y is the base line
    }

    fun textWidth(s: String, size: Double, bold: Boolean = false): Double = face(size, bold).advance(s)

    private fun paint(fill: Color, stroke: Color, line: Double) {
        if (fill.alpha > 0.0) {
            use(fill)
            dc.fillPreserve()
        }
        if (stroke.alpha > 0.0) {
            // gg scales a line width with the transform on the CPU, but not on the GPU. So: always in pixels.
            use(stroke)
            dc.push()
            dc.identity()
            dc.setLineWidth(line * scale)
            dc.strokePreserve()
            dc.pop()
        }
        dc.clearPath()
    }

    private fun use(c: Color) {
        dc.setRGBA(((c.rgb shr 16) and 0xFF) / 255.0, ((c.rgb shr 8) and 0xFF) / 255.0, (c.rgb and 0xFF) / 255.0, c.alpha)
    }

    /** Runs [block] with the origin at [at], turned by [angle]. */
    inline fun place(at: Vec2, angle: Double = 0.0, block: Pen.() -> Unit) {
        dc.push()
        dc.translate(at.x, at.y)
        dc.rotate(angle)
        block()
        dc.pop()
    }

    /** Runs [block] in the metres of [camera], y up. */
    fun through(camera: Camera, block: Pen.() -> Unit) {
        dc.push()
        dc.translate(camera.origin.x, camera.origin.y)
        dc.scale(camera.scale, -camera.scale)
        scale = camera.scale
        block()
        scale = 1.0
        dc.pop()
    }

    /**
     * Draws [block] over everything before it. Within one clip region gg's GPU backend draws all circles and
     * upright rectangles first, then polygons, then lines, then text. A changed clip starts a new region, so
     * every other layer sets one that is as large as the picture.
     */
    fun layer(block: Pen.() -> Unit) {
        oddLayer = !oddLayer
        dc.push()
        if (oddLayer) {
            val here = dc.getTransform()
            dc.identity()
            dc.clipRect(0.0, 0.0, width, height)
            dc.setTransform(here)
        }
        block()
        dc.pop()
    }
}

/** Shows at least [view] (metres) in a picture of [width] x [height] pixels. */
class Camera(view: Bounds, width: Double, height: Double) {
    /** Pixels per metre. */
    val scale: Double = min(width / (view.right - view.left), height / (view.top - view.bottom))

    /** The pixel of the world's origin. */
    val origin: Vec2 = Vec2(
        width / 2.0 - (view.left + view.right) / 2.0 * scale,
        height / 2.0 + (view.bottom + view.top) / 2.0 * scale,
    )

    fun toScreen(p: Vec2) = Vec2(origin.x + p.x * scale, origin.y - p.y * scale)
    fun toWorld(px: Vec2) = Vec2((px.x - origin.x) / scale, (origin.y - px.y) / scale)
}

private val regular = newFontSource(regularFont)
private val bold = newFontSource(boldFont)
private val faces = mutableMapOf<Double, Face>()

private fun face(size: Double, heavy: Boolean): Face =
    faces.getOrPut(if (heavy) -size else size) { (if (heavy) bold else regular).face(size)!! }
