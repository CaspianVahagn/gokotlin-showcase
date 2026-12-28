package eva.hud

/** An axis-aligned rectangle in logical pixels. Pure Kotlin: the layout and the widgets compute with it, only the painter converts. */
data class Area(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    val cx: Float get() = x + w / 2f
    val cy: Float get() = y + h / 2f
    val isEmpty: Boolean get() = w <= 0f || h <= 0f

    fun contains(px: Float, py: Float): Boolean = px >= x && px < x + w && py >= y && py < y + h

    /** Shrinks by [d] on every side; never negative. */
    fun inset(d: Float): Area = inset(d, d, d, d)

    fun inset(left: Float, top: Float, right: Float, bottom: Float): Area {
        val nw = w - left - right
        val nh = h - top - bottom
        return Area(x + left, y + top, if (nw < 0f) 0f else nw, if (nh < 0f) 0f else nh)
    }

    /** The top strip of height [height] (clamped to this area). */
    fun topStrip(height: Float): Area = Area(x, y, w, minF(height, h))

    /** What remains below the top strip of height [height] and a [gap]. */
    fun below(height: Float, gap: Float): Area = inset(0f, minF(height + gap, h), 0f, 0f)

    /** The bottom strip of height [height]. */
    fun bottomStrip(height: Float): Area {
        val hh = minF(height, h)
        return Area(x, y + h - hh, w, hh)
    }

    /** What remains above the bottom strip of height [height] and a [gap]. */
    fun above(height: Float, gap: Float): Area = inset(0f, 0f, 0f, minF(height + gap, h))

    fun leftStrip(width: Float): Area = Area(x, y, minF(width, w), h)

    fun rightStrip(width: Float): Area {
        val ww = minF(width, w)
        return Area(x + w - ww, y, ww, h)
    }

    /** Pixel-snapped copy (whole-pixel edges keep 1 px lines crisp). */
    fun snapped(): Area {
        val nx = roundF(x)
        val ny = roundF(y)
        return Area(nx, ny, roundF(x + w) - nx, roundF(y + h) - ny)
    }

    companion object {
        val ZERO = Area(0f, 0f, 0f, 0f)
    }
}

fun minF(a: Float, b: Float): Float = if (a < b) a else b

fun maxF(a: Float, b: Float): Float = if (a > b) a else b

fun clampF(v: Float, lo: Float, hi: Float): Float = if (v < lo) lo else if (v > hi) hi else v

fun roundF(v: Float): Float = if (v >= 0f) (v + 0.5f).toInt().toFloat() else -((-v + 0.5f).toInt().toFloat())

fun clampD(v: Double, lo: Double, hi: Double): Double = if (v < lo) lo else if (v > hi) hi else v
