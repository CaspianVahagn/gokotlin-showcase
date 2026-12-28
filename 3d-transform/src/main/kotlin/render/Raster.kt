package render

import gokotlin.concurrent.group
import shapes.*
import space.*
import ui.Picture
import go.runtime.numCPU
import kotlin.math.ceil
import kotlin.math.floor

/** A [mesh] at a place in space, turned by [turn]. */
class Body(val mesh: Mesh, val turn: Quaternion, val place: Vec3)

/** `teapot turnedBy q` */
infix fun Mesh.turnedBy(q: Quaternion) = Body(this, q, Vec3.ZERO)

/** `teapot turnedBy q movedTo p` */
infix fun Body.movedTo(place: Vec3) = Body(mesh, turn, place)

/** A corner of a triangle in space and in the picture. */
private value class Corner(val pixel: Pixel, val at: Vec3, val normal: Vec3)

private class Face(val a: Corner, val b: Corner, val c: Corner, val color: Color)

/**
 * A picture with a z-buffer: every pixel remembers how near its surface is, and only a nearer one replaces it. Sorting the triangles by depth would
 * be shorter, but it has no right order where the arrows go through the teapot, or the handle through the body.
 * Every pixel is [FINE] x [FINE] samples, for smooth edges.
 */
class Raster(val width: Int, val height: Int, private val paper: Color) {
    private val columns = width * FINE
    private val rows = height * FINE
    private val near = DoubleArray(columns * rows)
    private val colors = Array(columns * rows) { paper }

    val picture = Picture(width, height)
    val camera = Camera(eye = Vec3(0.0, 1.6, 9.0), lookAt = Vec3.ZERO, angle = 34.0.degrees, columns, rows)

    /** Draws the [bodies] on an empty [picture]. Every goroutine has some lines of it for itself, so none waits for another. */
    fun draw(bodies: List<Body>) {
        val faces = bodies.flatMap { visible(it) }
        val bands = numCPU()
        group {
            for (n in 0..<bands) go {
                val top = n * height / bands
                val bottom = (n + 1) * height / bands
                for (i in top * FINE * columns..<bottom * FINE * columns) {
                    near[i] = 0.0
                    colors[i] = paper
                }
                for (face in faces) fill(face, top * FINE, bottom * FINE - 1)
                for (y in top..<bottom) for (x in 0..<width) average(x, y).let { picture.set(x, y, it.r, it.g, it.b) }
            }
        }
        picture.version++
    }

    /** The triangles of a [body] in the picture, without those of a solid one that look away from the eye. */
    private fun visible(body: Body): List<Face> {
        val corners = body.mesh.vertices.map {
            val at = (it.at rotatedBy body.turn) + body.place
            (camera project at)?.let { pixel -> Corner(pixel, at, it.normal rotatedBy body.turn) }
        }
        return body.mesh.triangles.mapNotNull {
            val a = corners[it.a]
            val b = corners[it.b]
            val c = corners[it.c]
            when {
                a == null || b == null || c == null -> null
                body.mesh.solid && area(a.pixel, b.pixel, c.pixel) >= 0.0 -> null
                else -> Face(a, b, c, it.color)
            }
        }
    }

    private fun fill(face: Face, top: Int, bottom: Int) {
        val a = face.a.pixel
        val b = face.b.pixel
        val c = face.c.pixel
        val whole = area(a, b, c)
        if (whole == 0.0) return
        val side = if (whole < 0.0) 1.0 else -1.0 // the back of a triangle has the normal the other way round: the inside of the teapot
        for (y in maxOf(top, ceil(minOf(a.y, b.y, c.y) - 0.5).toInt())..minOf(bottom, floor(maxOf(a.y, b.y, c.y) - 0.5).toInt())) {
            for (x in maxOf(0, ceil(minOf(a.x, b.x, c.x) - 0.5).toInt())..minOf(columns - 1, floor(maxOf(a.x, b.x, c.x) - 0.5).toInt())) {
                // The shares of the corners: each is the area of the triangle that the point makes with the other two.
                val p = Pixel(x + 0.5, y + 0.5, 0.0)
                val u = area(p, b, c) / whole
                val v = area(a, p, c) / whole
                val w = 1.0 - u - v
                if (u < 0.0 || v < 0.0 || w < 0.0) continue
                val here = u * a.near + v * b.near + w * c.near
                val i = y * columns + x
                if (here <= near[i]) continue
                near[i] = here
                // In space the shares are others than in the picture: a corner counts as much as it is near.
                val at = (u * a.near * face.a.at + v * b.near * face.b.at + w * c.near * face.c.at) / here
                val normal = (u * a.near * face.a.normal + v * b.near * face.b.normal + w * c.near * face.c.normal).unit
                colors[i] = lit(face.color, at, side * normal)
            }
        }
    }

    /** The light of a lamp far away and a little from everywhere, with the highlight of Blinn: the closer the normal to half way between lamp and eye. */
    private fun lit(color: Color, at: Vec3, n: Vec3): Color {
        val toEye = (camera.eye - at).unit
        val day = 0.36 + 0.12 * n.y + 0.66 * (n dot LAMP).coerceAtLeast(0.0)
        val shine = 0.35 * power((n dot (LAMP + toEye).unit).coerceAtLeast(0.0), 6)
        return color * day + Color(shine, shine, shine)
    }

    /** The color of a pixel: the average of its samples. */
    private fun average(x: Int, y: Int): Color {
        var sum = Color(0.0, 0.0, 0.0)
        for (row in y * FINE..<(y + 1) * FINE) for (column in x * FINE..<(x + 1) * FINE) sum += colors[row * columns + column]
        return sum * (1.0 / (FINE * FINE))
    }
}

/** Twice the area of a triangle in the picture, negative when it goes against the clock there (y points down). */
private fun area(a: Pixel, b: Pixel, c: Pixel): Double = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)

/** x to the power of 2 to the power of [doublings]. */
private fun power(x: Double, doublings: Int): Double {
    var p = x
    repeat(doublings) { p *= p }
    return p
}

private const val FINE = 2
private val LAMP = Vec3(-0.5, 0.8, 0.75).unit
