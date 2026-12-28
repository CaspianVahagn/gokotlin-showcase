@file:GoBlankImport("github.com/gogpu/gg/gpu")

package ui

import gokotlin.GoBlankImport
import go.github.com.gogpu.gg.closeAccelerator
import go.github.com.gogpu.gg.newContext
import go.github.com.gogpu.gg.integration.ggcanvas.Canvas
import go.github.com.gogpu.gg.integration.ggcanvas.RenderTarget
import go.github.com.gogpu.gg.integration.ggcanvas.new as newCanvas
import go.github.com.gogpu.gogpu.Context
import go.github.com.gogpu.gogpu.defaultConfig
import go.github.com.gogpu.gogpu.newApp
import go.github.com.gogpu.gpucontext.Key
import go.github.com.gogpu.gpucontext.MouseButtonLeft
import go.image.png.encode
import go.os.create
import go.os.getenv
import go.os.setenv
import go.os.use
import go.time.now
import go.time.since

/** What a window shows, and what it hears. Input and drawing never run at the same time. */
interface Screen {
    val title: String
    val width: Int
    val height: Int

    /** One frame, [seconds] after the last one. */
    fun draw(pen: Pen, width: Int, height: Int, seconds: Double)
    fun press(p: Point)
    fun move(p: Point)
    fun release()

    /** Returns false to close the window. */
    fun key(key: Key): Boolean
}

/**
 * Shows [screen] until it is closed. The window draws all the time, as a game does; the settings below work around the
 * same gogpu and gg behaviour as in the gokt-physics example.
 * With a [shot] it writes what the graphics card has drawn after a second to that PNG file, and closes: the test of the real window.
 */
fun openWindow(screen: Screen, shot: String = "") {
    if (getenv("GOGPU_SUBPIXEL_LAYOUT") == "") setenv("GOGPU_SUBPIXEL_LAYOUT", "none")
    val app = newApp(defaultConfig().withTitle(screen.title).withSize(screen.width, screen.height).withContinuousRender(true))
    val input = app.eventSource()
    input.onMousePress { button, x, y -> if (button == MouseButtonLeft) screen.press(Point(x, y)) }
    input.onMouseMove { x, y -> screen.move(Point(x, y)) }
    input.onMouseRelease { button, _, _ -> if (button == MouseButtonLeft) screen.release() }
    input.onFocus { focused -> if (!focused) screen.release() }
    input.onKeyPress { e -> if (!screen.key(e.key)) app.quit() }

    var canvas: Canvas? = null
    var easel: GpuEasel? = null
    fun paint(frame: Context, seconds: Double) {
        val c = canvas ?: newCanvas(app.gpuContextProvider(), frame.width(), frame.height()).also { canvas = it }
        val e = easel ?: GpuEasel(frame.renderer()!!).also { easel = it }
        c.draw { dc ->
            dc.setDamageTracking(false)
            screen.draw(Pen(dc, e), frame.width(), frame.height(), seconds)
        }
        val target: Any = frame.renderTarget()
        c.render(target as RenderTarget)
    }

    val start = now()
    var last = start
    var frames = 0
    app.onDraw { frame ->
        val seconds = since(last).seconds()
        last = now()
        paint(frame, seconds)
        frames++
        if (shot != "" && since(start).seconds() > 1.0) {
            val image = frame.renderer()!!.renderToImage(frame.width(), frame.height()) { paint(it, 0.0) }
            create(shot).use { encode(it, image) }
            println("$shot after $frames frames")
            app.quit()
        }
    }
    app.onClose {
        easel?.close()
        canvas?.close()
    }
    app.run()
}

/** One frame of [screen] on the CPU, without a display. */
fun savePng(screen: Screen, path: String) {
    closeAccelerator()
    val dc = newContext(screen.width, screen.height)
    screen.draw(Pen(dc, CpuEasel()), screen.width, screen.height, 0.0)
    dc.savePNG(path)
    dc.close()
}
