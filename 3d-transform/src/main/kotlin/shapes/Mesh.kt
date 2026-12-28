package shapes

import space.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Red, green and blue from 0 to 1. */
value class Color(val r: Double, val g: Double, val b: Double) {
    operator fun plus(o: Color) = Color(r + o.r, g + o.g, b + o.b)
    operator fun times(k: Double) = Color(r * k, g * k, b * k)
}

fun rgb(hex: Int) = Color((hex shr 16 and 0xFF) / 255.0, (hex shr 8 and 0xFF) / 255.0, (hex and 0xFF) / 255.0)

value class Vertex(val at: Vec3, val normal: Vec3)

/** Three indices into the vertices, against the clock seen from outside. */
value class Triangle(val a: Int, val b: Int, val c: Int, val color: Color)

/** A surface of triangles. A [solid] one hides its inside from every direction; of another one both sides may be seen. */
class Mesh(val vertices: List<Vertex>, val triangles: List<Triangle>, val solid: Boolean)

class MeshBuilder {
    private val vertices = mutableListOf<Vertex>()
    private val triangles = mutableListOf<Triangle>()

    /** A flat polygon without dents, its [corners] against the clock seen from outside. */
    fun flat(color: Color, vararg corners: Vec3) {
        val normal = (corners[1] - corners[0] cross corners[2] - corners[0]).unit
        val first = vertices.size
        for (corner in corners) vertices += Vertex(corner, normal)
        for (n in 1..<corners.size - 1) triangles += Triangle(first, first + n, first + n + 1, color)
    }

    /** A bent sheet: [surface] for u and v from 0 to 1 in [steps] steps each. */
    fun sheet(color: Color, steps: Int, surface: (Double, Double) -> Vertex) {
        val first = vertices.size
        for (i in 0..steps) for (j in 0..steps) vertices += surface(i / steps.toDouble(), j / steps.toDouble())
        for (i in 0..<steps) for (j in 0..<steps) {
            val a = first + i * (steps + 1) + j
            val b = a + steps + 1
            triangles += Triangle(a, b, b + 1, color)
            triangles += Triangle(a, b + 1, a + 1, color)
        }
    }

    fun mesh(solid: Boolean) = Mesh(vertices, triangles, solid)
}

fun mesh(solid: Boolean, build: MeshBuilder.() -> Unit): Mesh = MeshBuilder().apply(build).mesh(solid)

/** A cube around the origin, every face in its own colour. */
fun cube(side: Double): Mesh = mesh(solid = true) {
    val h = side / 2.0
    val turns = listOf(
        0.0 around Vec3.UP, 90.0.degrees around Vec3.UP, 180.0.degrees around Vec3.UP, 270.0.degrees around Vec3.UP,
        90.0.degrees around Vec3.RIGHT, -90.0.degrees around Vec3.RIGHT,
    )
    val front = listOf(Vec3(-h, -h, h), Vec3(h, -h, h), Vec3(h, h, h), Vec3(-h, h, h))
    for ((turn, color) in turns.zip(FACES)) {
        val (a, b, c, d) = front.map { it rotatedBy turn }
        flat(color, a, b, c, d)
    }
}

/** A pyramid with a square base, the middle of its height in the origin. */
fun pyramid(side: Double, height: Double): Mesh = mesh(solid = true) {
    val apex = height / 2.0 * Vec3.UP
    val base = List(4) { Vec3(-side / 2.0, -height / 2.0, side / 2.0) rotatedBy (it * 90.0.degrees around Vec3.UP) }
    for (n in 0..3) flat(FACES[n], base[n], base[(n + 1) % 4], apex)
    flat(FACES[4], base[3], base[2], base[1], base[0])
}

/** An arrow from `-length` to `length` along z. */
fun arrow(length: Double, radius: Double, color: Color): Mesh = mesh(solid = true) {
    fun ring(z: Double, r: Double) = Array(SIDES) { Vec3(r * cos(2.0 * PI * it / SIDES), r * sin(2.0 * PI * it / SIDES), z) }
    val neck = length - 6.0 * radius
    val start = ring(-length, radius)
    val end = ring(neck, radius)
    val head = ring(neck, 2.5 * radius)
    val tip = length * Vec3.FRONT
    for (n in 0..<SIDES) {
        val m = (n + 1) % SIDES
        flat(color, start[n], start[m], end[m], end[n])
        flat(color, head[n], head[m], tip)
    }
    flat(color, *start.reversedArray())
    flat(color, *head.reversedArray())
}

private const val SIDES = 12
private val FACES = listOf(0xD8574A, 0x4E9F5B, 0xE6B93D, 0x4877C9, 0xE8E4DA, 0x9A62B8).map { rgb(it) }
