package ui

import kotlin.math.floor
import go.github.com.gogpu.gg.Context
import go.github.com.gogpu.gg.Pattern
import go.github.com.gogpu.gg.RGBA
import go.github.com.gogpu.gogpu.Renderer
import go.github.com.gogpu.gogpu.Texture

/** Pixels in memory, four bytes each: red, green, blue and 255. */
class Picture(val width: Int, val height: Int) {
    val bytes = ByteArray(4 * width * height)

    /** Counted up by whoever has drawn it, so that the graphics card gets it only when it is new. */
    var version = 0

    fun set(x: Int, y: Int, r: Double, g: Double, b: Double) {
        val at = 4 * (y * width + x)
        bytes[at] = byte(r)
        bytes[at + 1] = byte(g)
        bytes[at + 2] = byte(b)
        bytes[at + 3] = -1
    }
}

private fun byte(share: Double): Byte = (share.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt().toByte()

/**
 * Brings a [Picture] onto a gg canvas. gg's image functions cannot be used from here, and a pattern, the way that remains, is lost on the
 * graphics card. So there are two: a pattern on the CPU, and in the window a texture of gogpu.
 */
interface Easel {
    fun show(dc: Context, picture: Picture, x: Double)
}

class CpuEasel : Easel {
    override fun show(dc: Context, picture: Picture, x: Double) {
        dc.setFillPattern(Paint(picture, x))
        dc.drawRectangle(x, 0.0, picture.width.toDouble(), picture.height.toDouble())
        dc.fill()
    }

    private class Paint(private val picture: Picture, private val left: Double) : Pattern {
        override fun colorAt(x: Double, y: Double): RGBA {
            val at = 4 * (floor(y).toInt().coerceIn(0, picture.height - 1) * picture.width + floor(x - left).toInt().coerceIn(0, picture.width - 1))
            return RGBA().apply { r = share(picture.bytes[at]); g = share(picture.bytes[at + 1]); b = share(picture.bytes[at + 2]); a = 1.0 }
        }

        private fun share(b: Byte) = (b.toInt() and 0xFF) / 255.0
    }
}

class GpuEasel(private val renderer: Renderer) : Easel {
    private var texture: Texture? = null
    private var shown: Picture? = null
    private var version = 0

    override fun show(dc: Context, picture: Picture, x: Double) {
        var now = texture
        if (now == null || shown !== picture) {
            now?.destroy()
            now = renderer.newTextureFromRGBA(picture.width, picture.height, picture.bytes)
        } else if (version != picture.version) {
            now.updateData(picture.bytes)
        }
        texture = now
        shown = picture
        version = picture.version
        dc.drawGPUTextureBase(now.textureView(), x, 0.0, picture.width, picture.height)
    }

    fun close() { texture?.destroy() }
}
