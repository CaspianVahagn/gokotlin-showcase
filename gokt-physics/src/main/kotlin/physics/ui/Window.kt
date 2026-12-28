@file:GoBlankImport("github.com/gogpu/gg/gpu")

package physics.ui

import gokotlin.GoBlankImport
import physics.engine.Vec2
import go.github.com.gogpu.gg.integration.ggcanvas.Canvas
import go.github.com.gogpu.gg.integration.ggcanvas.new as newCanvas
import go.github.com.gogpu.gogpu.App
import go.github.com.gogpu.gogpu.Context
import go.github.com.gogpu.gogpu.defaultConfig
import go.github.com.gogpu.gogpu.newApp
import go.github.com.gogpu.gpucontext.MouseButtonLeft
import go.os.getenv
import go.os.setenv

/**
 * The bridge between a [Scene] and gogpu: the window and its input come from gogpu, the picture from gg, and
 * gg's own ggcanvas puts a gg context on the window's surface.
 *
 * gogpu runs the input handlers on the main thread and the drawing on a render thread, but the main thread waits while
 * a frame is drawn, so the two never run at the same time and a scene needs no locks. Positions of the mouse and
 * sizes are both in logical pixels, whatever the scale of the display.
 */
internal class Window(private val scene: Scene) {
    private val app: App = newApp(defaultConfig().withTitle(scene.title).withSize(scene.width, scene.height))
    private val pacer = Pacer(scene.fps, { app.requestRedraw() }, { seconds, over -> scene.stalled(seconds, over) })
    private val frames = scene.frames
    private var canvas: Canvas? = null

    fun redraw() = pacer.mark()
    fun quit() = app.quit()

    fun run(opened: () -> Unit) {
        // Without this setting ggcanvas asks for the font smoothing before every frame, and gogpu starts the program fc-match for it.
        if (getenv("GOGPU_SUBPIXEL_LAYOUT") == "") setenv("GOGPU_SUBPIXEL_LAYOUT", "none")
        val input = app.eventSource()
        input.onMouseMove { x, y -> pointed(Vec2(x, y)) { scene.mouse.move(it) } }
        input.onMousePress { button, x, y -> if (button == MouseButtonLeft) pointed(Vec2(x, y)) { scene.mouse.press(it) } }
        input.onMouseRelease { button, x, y -> if (button == MouseButtonLeft) pointed(Vec2(x, y)) { scene.mouse.release(it) } }
        input.onFocus { focused -> if (!focused) handled { scene.mouse.cancel() } }
        input.onKeyPress { e -> scene.shortcuts.actions[e.key]?.let { action -> handled { scene.(action)() } } }
        app.onDraw { frame ->
            pacer.begun()
            guarded {
                // Not earlier: `requestRedraw` from another goroutine is a data race in gogpu until its loop runs.
                if (pacer.start()) opened()
                draw(frame)
            }
        }
        app.onClose {
            pacer.stop()
            scene.closed()
            canvas?.close()
        }
        app.run()
    }

    private fun pointed(at: Vec2, action: (Vec2) -> Unit) = handled {
        frames.pointed(at)
        action(at)
    }

    private fun handled(action: () -> Unit) {
        guarded(action)
        pacer.mark()
    }

    private fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (e: Throwable) {
            scene.fail(e)
        }
    }

    private fun draw(frame: Context) {
        frames.begin(pacer.resumed.swap(false), "${frame.width()}x${frame.height()} @${frame.scaleFactor()} ${frame.backend()}")
        val c = canvas ?: newCanvas(app.gpuContextProvider(), frame.width(), frame.height()).also { canvas = it }
        c.draw { dc ->
            // gg reports only the texts as changed, and the desktop then shows old pictures around them.
            // Without its reports the whole window counts as changed, which is true here.
            dc.setDamageTracking(false)
            Pen(dc, frame.width().toDouble(), frame.height().toDouble()).(scene.paint)()
        }
        c.render(frame.renderTarget())
        if (frames.end()) scene.everySecond(frames.report)
        if (scene.moving()) pacer.mark()
    }
}
