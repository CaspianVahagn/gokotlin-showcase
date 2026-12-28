package ui

import kotlin.math.floor
import go.github.com.gogpu.gg.Context
import go.github.com.gogpu.gg.text.newFontSource
import go.golang.org.x.image.font.gofont.gobold.ttf as boldFont
import go.golang.org.x.image.font.gofont.goregular.ttf as regularFont

/** The few things that the panel is made of, on a gg context. Colours are 0xRRGGBB. */
class Pen(private val dc: Context, private val easel: Easel) {
    fun box(area: Area, color: Int, round: Double = 0.0) {
        use(color)
        if (round > 0.0) dc.drawRoundedRectangle(area.x, area.y, area.width, area.height, round)
        else dc.drawRectangle(area.x, area.y, area.width, area.height)
        dc.fill()
    }

    fun dot(x: Double, y: Double, radius: Double, color: Int) {
        use(color)
        dc.drawCircle(x, y, radius)
        dc.fill()
    }

    /** [s] with its base line at [y]; [share] 0 begins at [x], 0.5 has its middle there, 1 ends there. */
    fun text(s: String, x: Double, y: Double, color: Int, size: Double = 14.0, share: Double = 0.0, bold: Boolean = false) {
        use(color)
        val face = (if (bold) heavy else regular).face(size)!!
        dc.setFont(face)
        dc.drawString(s, floor(x - share * face.advance(s) + 0.5), floor(y + 0.5))
    }

    /** The [picture] with its left edge at [x]; on the graphics card it is below everything else. */
    fun picture(picture: Picture, x: Double) = easel.show(dc, picture, x)

    private fun use(color: Int) = dc.setRGB((color shr 16 and 0xFF) / 255.0, (color shr 8 and 0xFF) / 255.0, (color and 0xFF) / 255.0)
}

private val regular = newFontSource(regularFont)
private val heavy = newFontSource(boldFont)
