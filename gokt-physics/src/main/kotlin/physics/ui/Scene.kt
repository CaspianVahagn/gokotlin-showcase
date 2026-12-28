package physics.ui

import physics.engine.Vec2
import go.github.com.gogpu.gg.newContext
import go.github.com.gogpu.gg.closeAccelerator
import go.github.com.gogpu.gpucontext.Key

/**
 * A picture and what it reacts to, written with [scene]. [Scene.open] shows it in a window, [Scene.savePng] draws it
 * once on the CPU:
 *
 *     scene("Hello", 800, 600) {
 *         draw { circle(400.0, 300.0, 50.0, fill = Color(0xBF616A)) }
 *         keys { KeyEscape { quit() } }
 *         pointer { onPress { at -> println(at) } }
 *     }.open()
 */
@SceneDsl
class Scene(val title: String, val width: Int, val height: Int) {
    internal var paint: Pen.() -> Unit = {}
    internal val mouse = Pointer()
    internal val shortcuts = Keys()
    internal var moving: () -> Boolean = { false }

    /** The most frames per second; 0 is as many as the display takes. */
    var fps: Int = 60

    /** What the window measures. */
    val frames: Frames by lazy { Frames(fps) }

    private var opened: Scene.() -> Unit = {}
    internal var closed: () -> Unit = {}
    internal var everySecond: (FrameReport) -> Unit = {}
    internal var stalled: (Double, Boolean) -> Unit = { _, _ -> }
    private var failed: (Throwable) -> Unit = {}

    /** Set by [open], before the block of [onOpen] starts any goroutine. */
    private var window: Window? = null

    /** Draws a frame; it runs again for every frame, so it only reads the state of the moment. */
    fun draw(block: Pen.() -> Unit) { paint = block }

    fun pointer(block: Pointer.() -> Unit) = mouse.block()

    fun keys(block: Keys.() -> Unit) = shortcuts.block()

    /** As long as [condition] holds, frames follow each other; otherwise one is drawn after input and [redraw] only. */
    fun animateWhile(condition: () -> Boolean) { moving = condition }

    /** Runs once before the first frame; goroutines that call [redraw] start here. */
    fun onOpen(block: Scene.() -> Unit) { opened = block }

    /** Runs once before the window goes; goroutines that call [redraw] end here. */
    fun onClose(block: () -> Unit) { closed = block }

    /** Runs once a second with the numbers of that second, as long as frames are drawn. */
    fun onReport(block: (FrameReport) -> Unit) { everySecond = block }

    /** Runs when a frame that was asked for has not come for so many seconds, and again when it has come (`over`). */
    fun onStall(block: (seconds: Double, over: Boolean) -> Unit) { stalled = block }

    /** Runs with every exception of this scene; the window closes afterwards. It may be called from several goroutines. */
    fun onFailure(block: (Throwable) -> Unit) { failed = block }

    /** Reports [e] to [onFailure] and closes the window, from any goroutine. */
    fun fail(e: Throwable) {
        failed(e)
        quit()
    }

    /** Asks for a frame, from any goroutine that [onOpen] started. */
    fun redraw() { window?.redraw() }

    /** Closes the window. */
    fun quit() { window?.quit() }

    /** Shows the scene in a window until it is closed. Call it on the main goroutine. */
    fun open() {
        val w = Window(this)
        window = w
        w.run { this.(opened)() }
    }

    /** Draws one frame on the CPU, without a display. */
    fun savePng(path: String) {
        closeAccelerator()
        val dc = newContext(width, height)
        Pen(dc, width.toDouble(), height.toDouble()).(paint)()
        dc.savePNG(path)
        dc.close()
    }
}

/** What happens with the left mouse button; positions are logical pixels, as in [Pen]. */
@SceneDsl
class Pointer {
    internal var move: (Vec2) -> Unit = {}
    internal var press: (Vec2) -> Unit = {}
    internal var release: (Vec2) -> Unit = {}
    internal var cancel: () -> Unit = {}

    fun onMove(block: (Vec2) -> Unit) { move = block }
    fun onPress(block: (Vec2) -> Unit) { press = block }
    fun onRelease(block: (Vec2) -> Unit) { release = block }

    /** The window has lost the focus: a release may never come. */
    fun onCancel(block: () -> Unit) { cancel = block }
}

/** `KeyR { restart() }`: a key of gpucontext followed by its action. */
@SceneDsl
class Keys {
    internal val actions = mutableMapOf<Key, Scene.() -> Unit>()

    operator fun Key.invoke(action: Scene.() -> Unit) { actions[this] = action }
}

fun scene(title: String, width: Int, height: Int, block: Scene.() -> Unit): Scene = Scene(title, width, height).apply(block)
