package demo

import go.flag.int
import go.flag.parse
import go.flag.string
import go.time.now
import go.time.since
import gokotlin.fs.mkdirAll
import tracer.render
import tracer.x

fun main() {
    val outFlag = string("out", "pictures", "the directory for the PNG files")
    val widthFlag = int("width", 1280, "the width of the pictures; the height is 9/16 of it")
    val gridFlag = int("grid", 16, "paths per pixel: grid x grid")

    parse()

    val out = outFlag!!
    val width = widthFlag!!
    val grid = gridFlag!!

    println("draw raytraced objects with grid: $grid x $grid")

    mkdirAll(out)
    val size = width x width * 9 / 16
    for ((name, world) in scenes) {
        val start = now()
        val file = "$out/$name.png"
        world.render(camera, size, grid).savePng(file)
        println("$file  ${size.width} x ${size.height}, ${grid * grid} paths per pixel, ${"%.1f".format(since(start).seconds())} s")
    }
}
