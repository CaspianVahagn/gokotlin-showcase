package demo

import gokotlin.concurrent.AtomicBoolean
import gokotlin.concurrent.seconds
import gokotlin.concurrent.withCancel
import physics.sim.*
import physics.stopwatch
import physics.ui.Scene
import physics.ui.scene
import go.context.background
import go.fmt.fprintln
import go.github.com.gogpu.gpucontext.KeyD
import go.github.com.gogpu.gpucontext.KeyEscape
import go.github.com.gogpu.gpucontext.KeyF3
import go.github.com.gogpu.gpucontext.KeyN
import go.github.com.gogpu.gpucontext.KeyQ
import go.github.com.gogpu.gpucontext.KeyR
import go.os.exit
import go.os.stderr
import go.time.sleep

private const val WIDTH = 1280
private const val HEIGHT = 720

private const val USAGE = """usage: gokt-physics [options]
  --level N              start with level N (1 is the first)
  --fps N                the most frames per second (default 60); 0 is as many as the display takes
  --log FILE             write the numbers of every second, the shots and the errors to FILE; - is the standard output
  --auto SECONDS         play alone for a while, then quit and print what ran (a test of the real window)
  --screenshot OUT.png   simulate without a window, draw one frame on the CPU and exit
    --ticks N            ticks before the picture (default 120, one second)
    --shot ANGLE,CHARGE  fire at ANGLE degrees with CHARGE from 0 to 1; repeatable, one shot every 90 ticks
  --bench                ticks per second without UI for stacks of 50, 200 and 500 bodies"""

class Options {
    var screenshot = ""
    var ticks = 120
    var level = 1
    var bench = false
    var auto = 0
    var fps = 60
    var log = ""
    val shots = mutableListOf<Fire>()
}

fun parse(args: Array<String>): Options {
    val o = Options()
    var i = 0
    fun value(): String {
        i++
        return args.getOrNull(i) ?: throw IllegalArgumentException("${args[i - 1]} needs a value")
    }
    fun number(): Int = value().let { it.toIntOrNull() ?: throw IllegalArgumentException("'$it' is not a number") }
    while (i < args.size) {
        when (val a = args[i]) {
            "--screenshot" -> o.screenshot = value()
            "--ticks" -> o.ticks = number()
            "--level" -> o.level = number()
            "--fps" -> o.fps = number()
            "--log" -> o.log = value()
            "--auto" -> o.auto = number()
            "--shot" -> o.shots.add(shot(value()))
            "--bench" -> o.bench = true
            else -> throw IllegalArgumentException("unknown option '$a'\n$USAGE")
        }
        i++
    }
    return o
}

private fun shot(s: String): Fire {
    val parts = s.split(",").mapNotNull { it.toDoubleOrNull() }
    if (parts.size != 2) throw IllegalArgumentException("'$s' is not ANGLE,CHARGE")
    return Fire(parts[0] * kotlin.math.PI / 180.0, parts[1])
}

fun main(args: Array<String>) {
    val o = try {
        parse(args)
    } catch (e: IllegalArgumentException) {
        fprintln(stderr, "gokt-physics: ${e.message}")
        exit(2)
        return
    }
    when {
        o.bench -> bench()
        o.screenshot != "" -> screenshot(o)
        else -> play(o)
    }
}

/** The game in a window: the simulation in its own goroutine, input and drawing here. */
private fun play(o: Options) {
    val (ctx, cancel) = background().withCancel()
    val clock = stopwatch()
    val log = Log(o.log)
    val failed = AtomicBoolean()
    val sim = Simulation(arena, clock)
    repeat(o.level - 1) { sim.send(NextLevel) }
    val view = View(clock, fire = { sim.send(it) })
    var drawn = 0

    val game = scene("gokt-physics", WIDTH, HEIGHT) {
        fps = o.fps
        val debug = Debug(view, frames, clock, log)
        onOpen {
            sim.start(ctx, onFailure = { fail(it) }) { redraw() }
            if (o.auto > 0) go { playAlone(sim, o.auto) { quit() } }
        }
        onClose {
            cancel()
            // The simulation closes its channel when it has ended: nothing runs on after the window.
            for (s in sim.snapshots) view.show(s)
        }
        onReport { debug.update(it) }
        onStall { seconds, over ->
            debug.write(if (over) "the frame has come after ${fixed(seconds, 1)} s" else "no frame for ${fixed(seconds, 1)} s: the window is hidden or the display is stuck")
        }
        onFailure {
            failed.store(true)
            log.error(it.stackTraceToString())
        }
        draw {
            takeSnapshots(sim, view)
            takeHits(sim, view)
            drawn++
            view.draw(this)
        }
        animateWhile { view.animated }
        pointer {
            onMove { view.aimAt(it) }
            onPress { view.aimAt(it); view.press() }
            onRelease {
                view.aimAt(it)
                view.release()?.let { shot -> debug.shot(shot) }
            }
            onCancel { view.cancel() }
        }
        keys {
            KeyN { sim.send(NextLevel) }
            KeyR { sim.send(Restart) }
            KeyF3 { debug.toggle() }
            KeyD { debug.toggle() }
            KeyEscape { quit() }
            KeyQ { quit() }
        }
    }
    game.open()
    if (failed.load()) exit(1)
    if (o.auto > 0) println("gokt-physics: $drawn frames, ${view.shown?.tick ?: 0} ticks in ${clock().toInt()} s")
}

private fun playAlone(sim: Simulation, seconds: Int, quit: () -> Unit) {
    repeat(seconds) { second ->
        sim.send(if (second % 8 == 7) NextLevel else Fire(0.05 + second % 5 * 0.06, 0.6 + second % 3 * 0.2))
        sleep(1.seconds)
    }
    quit()
}

private fun takeSnapshots(sim: Simulation, view: View) {
    while (true) {
        select {
            onReceiveOk(sim.snapshots) { s, ok -> if (ok) view.show(s) else return }
            default { return }
        }
    }
}

private fun takeHits(sim: Simulation, view: View) {
    while (true) {
        select {
            onReceive(sim.hits) { view.show(it) }
            default { return }
        }
    }
}

/** The same rules and the same view without goroutine, window and clock: equal options give equal pictures. */
private fun screenshot(o: Options) {
    val game = Game(arena)
    repeat(o.level - 1) { game.handle(NextLevel) }
    var tick = 0
    val view = View(clock = { tick / arena.ticksPerSecond.toDouble() }, fire = { })
    view.show(game.snapshot())
    while (tick < o.ticks) {
        if (tick % 90 == 0) o.shots.getOrNull(tick / 90)?.let {
            view.turnTo(it.angle)
            game.handle(it)
        }
        tick++
        game.tick()
        view.show(game.snapshot())
        for (h in game.hits) view.show(h)
    }
    tick += DELAY_TICKS // so the picture shows the end of the last tick
    val picture: Scene = scene("", WIDTH, HEIGHT) { draw { view.draw(this) } }
    picture.savePng(o.screenshot)
    println("gokt-physics: wrote ${o.screenshot} after ${o.ticks} ticks")
}
