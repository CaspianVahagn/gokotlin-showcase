package demo

import geometry.*
import tracer.*

private val copper = metal(0.95, 0.52, 0.36)
private val silver = metal(0.95, 0.95, 0.96)
private val gold = metal(1.00, 0.74, 0.30)

private val floor = Plane(Vec3.UP, 0.0) of Checkerboard(
    even = Material(gray(0.72)) rough 0.4,
    odd = Material(Color(0.05, 0.07, 0.10)) rough 0.4,
)

private val lamp = Lamp(squarePanel(center = Vec3(-6.0, 6.0, -1.5), facing = Vec3.ZERO, side = 2.4), Color(58.0, 53.0, 45.0))
private val sky = Sky(horizon = Color(0.52, 0.49, 0.45), zenith = Color(0.08, 0.17, 0.40))

val camera = Camera(eye = Vec3(0.4, 3.1, 8.6), lookAt = Vec3(0.1, 0.85, 0.0), angle = 46.0)

/** A cube, a sphere and a pyramid on a checkerboard, each of its own material. */
private fun scene(onCube: Material, onSphere: Material, onPyramid: Material) = World(
    listOf(
        floor,
        cube(Vec3(-2.1, 0.0, 0.2), side = 1.6, yaw = 1.12) of onCube,
        Sphere(Vec3(0.1, 1.0, -0.9), 1.0) of onSphere,
        pyramid(Vec3(2.1, 0.0, 0.3), side = 1.9, height = 2.0, yaw = 0.35) of onPyramid,
    ),
    lamp, sky,
)

/** The pictures by the names of their files: the same three metals, only the roughness changes. */
val scenes = listOf(
    "mirror" to scene(copper rough 0.0, silver rough 0.0, gold rough 0.0),
    "roughness-1" to scene(copper rough 0.1, silver rough 0.35, gold rough 0.6),
    "roughness-2" to scene(copper rough 0.6, silver rough 0.1, gold rough 0.35),
)
