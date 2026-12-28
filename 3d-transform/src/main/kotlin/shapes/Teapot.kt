package shapes

import space.*

/*
 * The Utah teapot: Martin Newell's 32 bicubic patches of 1975, with the bottom that was added later. The numbers are those of the well known
 * data set (306 points; GLUT stores 127 and mirrors them), written shorter: rim, body, lid and bottom are outlines turned around the axis,
 * handle and spout are tubes with a cross section of two halves.
 */

/** A point of an outline: `1.5 at 2.4` is 1.5 from the axis at height 2.4. */
private infix fun Double.at(height: Double) = Outline(this, height)
private value class Outline(val out: Double, val height: Double) {
    operator fun component1() = out
    operator fun component2() = height
}

private val lid = listOf(
    listOf(0.0 at 3.15, 0.8 at 3.15, 0.0 at 2.85, 0.2 at 2.7),
    listOf(0.2 at 2.7, 0.4 at 2.55, 1.3 at 2.55, 1.3 at 2.4),
)
private val rim = listOf(1.4 at 2.4, 1.3375 at 2.53125, 1.4375 at 2.53125, 1.5 at 2.4)
private val body = listOf(
    listOf(1.5 at 2.4, 1.75 at 1.875, 2.0 at 1.35, 2.0 at 0.9),
    listOf(2.0 at 0.9, 2.0 at 0.45, 1.5 at 0.225, 1.5 at 0.15),
)
private val bottom = listOf(1.5 at 0.15, 1.5 at 0.075, 1.425 at 0.0, 0.0 at 0.0)

/** Two opposite points of a tube, the one that is on the left on the way along it seen from the front first, and half the width there. */
private class Section(val left: Outline, val right: Outline, val width: Double)

private val handle = listOf(
    listOf(
        Section(-1.6 at 2.025, -1.5 at 2.25, 0.3), Section(-2.3 at 2.025, -2.5 at 2.25, 0.3),
        Section(-2.7 at 2.025, -3.0 at 2.25, 0.3), Section(-2.7 at 1.8, -3.0 at 1.8, 0.3),
    ),
    listOf(
        Section(-2.7 at 1.8, -3.0 at 1.8, 0.3), Section(-2.7 at 1.575, -3.0 at 1.35, 0.3),
        Section(-2.5 at 1.125, -2.65 at 0.9375, 0.3), Section(-2.0 at 0.9, -1.9 at 0.6, 0.3),
    ),
)
private val spout = listOf(
    listOf(
        Section(1.7 at 1.425, 1.7 at 0.6, 0.66), Section(2.6 at 1.425, 3.1 at 0.825, 0.66),
        Section(2.3 at 2.1, 2.4 at 2.025, 0.25), Section(2.7 at 2.4, 3.3 at 2.4, 0.25),
    ),
    listOf(
        Section(2.7 at 2.4, 3.3 at 2.4, 0.25), Section(2.8 at 2.475, 3.525 at 2.49375, 0.25),
        Section(2.9 at 2.475, 3.45 at 2.5125, 0.15), Section(2.8 at 2.4, 3.2 at 2.4, 0.15),
    ),
)

/** How far the control points of a quarter circle lie along the tangent. Exact would be 0.5523; Newell took 0.56. */
private const val ROUND = 0.56

/** The four patches of an [outline] that is turned around the y axis. */
private fun turned(outline: List<Outline>): List<Patch> = List(4) { quarter ->
    val turn = quarter * 90.0.degrees around Vec3.UP
    Patch(outline.map { (r, h) ->
        listOf(Vec3(r, h, 0.0), Vec3(r, h, -ROUND * r), Vec3(ROUND * r, h, -r), Vec3(0.0, h, -r)).map { it rotatedBy turn }
    })
}

/** The half of a tube at the back and the one at the front. */
private fun tube(sections: List<Section>): List<Patch> = listOf(-1.0, 1.0).map { side ->
    Patch(sections.map {
        val (a, b) = if (side < 0.0) it.left to it.right else it.right to it.left
        val z = side * it.width
        listOf(Vec3(a.out, a.height, 0.0), Vec3(a.out, a.height, z), Vec3(b.out, b.height, z), Vec3(b.out, b.height, 0.0))
    })
}

/** The parts by name: 8 + 4 + 8 + 4 + 4 + 4 patches. It stands on y = 0, the spout to the right. */
val teapotParts: Map<String, List<Patch>> = mapOf(
    "lid" to lid.flatMap { turned(it) },
    "rim" to turned(rim),
    "body" to body.flatMap { turned(it) },
    "bottom" to turned(bottom),
    "handle" to handle.flatMap { tube(it) },
    "spout" to spout.flatMap { tube(it) },
)

/** The teapot with the middle of its height in the origin, [height] high. */
fun teapot(height: Double, steps: Int = 10): Mesh = mesh(solid = false) { // open: one can look into the spout, and past the lid
    val scale = height / 3.15
    for (name in listOf("lid", "rim", "body", "bottom", "handle", "spout")) for (patch in teapotParts.getValue(name)) {
        sheet(GLAZE, steps) { u, v ->
            val vertex = patch.vertex(u, v)
            Vertex(scale * (vertex.at - 1.575 * Vec3.UP), vertex.normal)
        }
    }
}

private val GLAZE = rgb(0xE9DFC7)
