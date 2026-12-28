package tracer

import gokotlin.concurrent.group
import go.image.color.RGBA
import go.image.newRGBA
import go.image.png.encode
import go.image.rect
import go.os.create
import go.os.use

/** `960 x 540` */
infix fun Int.x(height: Int) = Size(this, height)

value class Size(val width: Int, val height: Int) {
    val aspect: Double get() = height.toDouble() / width
}

/** The light at every pixel, row by row from the top left corner. */
class Picture(val size: Size) {
    private val pixels = Array(size.width * size.height) { Color.BLACK }

    operator fun get(x: Int, y: Int): Color = pixels[y * size.width + x]
    operator fun set(x: Int, y: Int, color: Color) {
        pixels[y * size.width + x] = color
    }

    fun savePng(path: String) {
        val image = newRGBA(rect(0, 0, size.width, size.height))
        for (y in 0..<size.height) for (x in 0..<size.width) {
            val c = this[x, y].map { gamma(filmic(it)) * 255.0 + 0.5 }
            image.setRGBA(x, y, RGBA().apply { r = c.r.toInt().toUByte(); g = c.g.toInt().toUByte(); b = c.b.toInt().toUByte(); a = 255u })
        }
        create(path).use { encode(it, image) }
    }
}

/** What [camera] sees of the world, with [grid] x [grid] paths per pixel. A goroutine per row; the Go scheduler spreads them over the cores. */
fun World.render(camera: Camera, size: Size, grid: Int): Picture {
    val picture = Picture(size)
    group {
        for (y in 0..<size.height) go {
            for (x in 0..<size.width) picture[x, y] = pixel(camera, size, grid, x, y)
        }
    }
    return picture
}

/** The average of the paths through one pixel, one random path in every cell of a fine grid. */
fun World.pixel(camera: Camera, size: Size, grid: Int, x: Int, y: Int): Color {
    val rng = rngOf(x, y)
    var sum = Color.BLACK
    for (row in 0..<grid) for (column in 0..<grid) {
        val u = (x + (column + rng.next()) / grid) / size.width
        val v = (y + (row + rng.next()) / grid) / size.height
        sum += light(camera.through(2.0 * u - 1.0, (1.0 - 2.0 * v) * size.aspect), rng)
    }
    return sum / (grid * grid).toDouble()
}
