package eva.hud

import eva.theme.Rgb
import go.github.com.gogpu.gg.Context as GgContext
import go.github.com.gogpu.gg.FillRuleEvenOdd
import go.github.com.gogpu.gg.FillRuleNonZero
import go.github.com.gogpu.gg.Path
import go.github.com.gogpu.gg.parseSVGPath
import go.github.com.gogpu.gg.text.Face
import go.github.com.gogpu.gg.text.FontSource
import go.github.com.gogpu.gg.text.newFontSource

/*
 * A Painter into a CPU gg.Context: what a cached layer (Painter.layer) is drawn with. The picture is
 * rasterised once and then blitted as one image per frame, so a static board of thousands of pins,
 * traces and labels costs one draw call. Coordinates are the screen's; [ox], [oy] is the picture's
 * top-left corner on screen. The text uses the same font files as the HUD, centred vertically in
 * its box the way the gogpu/ui canvas does it.
 */
class ImagePainter(private val dc: GgContext, private val ox: Float, private val oy: Float) : Painter {
    private fun color(c: Rgb) {
        dc.setRGBA(c.r / 255.0, c.g / 255.0, c.b / 255.0, c.a / 255.0)
    }

    override fun fillRect(a: Area, c: Rgb) {
        if (a.isEmpty || c.a == 0) return
        color(c)
        dc.drawRectangle((a.x - ox).toDouble(), (a.y - oy).toDouble(), a.w.toDouble(), a.h.toDouble())
        dc.fill()
    }

    override fun strokeRect(a: Area, c: Rgb, width: Float) {
        if (a.isEmpty || c.a == 0) return
        color(c)
        dc.setLineWidth(width.toDouble())
        dc.drawRectangle((a.x - ox).toDouble(), (a.y - oy).toDouble(), a.w.toDouble(), a.h.toDouble())
        dc.stroke()
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, c: Rgb, width: Float) {
        if (c.a == 0) return
        color(c)
        dc.setLineWidth(width.toDouble())
        dc.moveTo((x1 - ox).toDouble(), (y1 - oy).toDouble())
        dc.lineTo((x2 - ox).toDouble(), (y2 - oy).toDouble())
        dc.stroke()
    }

    override fun fillPolygon(points: FloatArray, c: Rgb) {
        val n = points.size / 2
        if (n < 3 || c.a == 0) return
        color(c)
        dc.moveTo((points[0] - ox).toDouble(), (points[1] - oy).toDouble())
        for (i in 1 until n) dc.lineTo((points[2 * i] - ox).toDouble(), (points[2 * i + 1] - oy).toDouble())
        dc.closePath()
        dc.fill()
    }

    override fun strokeCircle(cx: Float, cy: Float, r: Float, c: Rgb, width: Float) {
        if (r <= 0f || c.a == 0) return
        color(c)
        dc.setLineWidth(width.toDouble())
        dc.drawCircle((cx - ox).toDouble(), (cy - oy).toDouble(), r.toDouble())
        dc.stroke()
    }

    override fun fillCircle(cx: Float, cy: Float, r: Float, c: Rgb) {
        if (r <= 0f || c.a == 0) return
        color(c)
        dc.drawCircle((cx - ox).toDouble(), (cy - oy).toDouble(), r.toDouble())
        dc.fill()
    }

    override fun text(s: String, a: Area, size: Float, c: Rgb, align: TextAlign, bold: Boolean) {
        if (s.isEmpty() || c.a == 0) return
        val face = hudFace(size, bold)
        dc.setFont(face)
        color(c)
        val m = face.metrics()
        val baseline = roundD((a.y - oy + size * TEXT_DROP).toDouble() + (a.h.toDouble() - (m.ascent + m.descent)) / 2.0 + m.ascent)
        val w = textWidth(s, size, bold).toDouble()
        val x = when (align) {
            TextAlign.LEFT -> (a.x - ox).toDouble()
            TextAlign.CENTER -> (a.x - ox).toDouble() + (a.w.toDouble() - w) / 2.0
            TextAlign.RIGHT -> (a.right - ox).toDouble() - w
        }
        dc.drawString(s, roundD(x), baseline)
    }

    override fun fillIcon(icon: Icon, a: Area, c: Rgb) {
        if (c.a == 0 || a.w <= 0f || a.h <= 0f) return
        val path = iconPath(icon)
        val k = minF(a.w / icon.w, a.h / icon.h).toDouble()
        color(c)
        dc.push()
        dc.translate((a.x - ox).toDouble(), (a.y - oy).toDouble())
        dc.scale(k, k)
        dc.setFillRule(FillRuleEvenOdd)
        dc.fillPath(path)
        dc.setFillRule(FillRuleNonZero)
        dc.pop()
    }

    override fun pushClip(a: Area) {
        dc.push()
        dc.clipRect((a.x - ox).toDouble(), (a.y - oy).toDouble(), a.w.toDouble(), a.h.toDouble())
    }

    override fun popClip() {
        dc.pop()
    }
}

private fun roundD(v: Double): Double = kotlin.math.floor(v + 0.5)

private var lastIcon: Icon? = null
private var lastIconPath: Path? = null

/** gg's path of [icon], parsed once (the HUD draws one icon, so one entry is enough). */
private fun iconPath(icon: Icon): Path {
    val known = lastIconPath
    if (lastIcon === icon && known != null) return known
    val p = parseSVGPath(icon.d)
    lastIcon = icon
    lastIconPath = p
    return p
}

private var regularSource: FontSource? = null
private var boldSource: FontSource? = null
private val faceMemo = mutableMapOf<String, Face>()

/** The HUD font's face of [size] px (bold or regular), parsed once and shared (drawing in layers and [textWidth]). */
fun hudFace(size: Float, bold: Boolean): Face {
    val key = (if (bold) "b" else "r") + size.toString()
    val known = faceMemo[key]
    if (known != null) return known
    var src = if (bold) boldSource else regularSource
    if (src == null) {
        src = newFontSource(if (bold) hudFontBold else hudFontRegular)
        if (bold) boldSource = src else regularSource = src
    }
    val f = src.face(size.toDouble())!!
    faceMemo[key] = f
    return f
}
