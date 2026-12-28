package physics.sim

import gokotlin.concurrent.onDone
import gokotlin.concurrent.onTick
import gokotlin.concurrent.seconds
import physics.stopwatch
import physics.world.Arena
import go.context.Context
import go.time.newTicker
import go.time.now
import go.time.since

/** After so many ticks in a row the simulation gives up catching up with the clock: the game runs slower instead. */
private const val MAX_BURST = 4

/** Snapshots that wait for a reader. */
private const val BACKLOG = 16

/**
 * Runs a [Game] in a goroutine of its own, which alone touches the world. Commands go in through a channel, immutable
 * snapshots and hits come out through two others. A reader that is slow or absent never holds the simulation up: it
 * finds the latest [BACKLOG] snapshots and has missed those before them.
 */
class Simulation(private val arena: Arena, private val clock: () -> Double = stopwatch()) {
    private val commands = Chan<Command>(64)

    /** One snapshot per tick, in order. Closed when the simulation has ended. */
    val snapshots = Chan<Snapshot>(BACKLOG)

    /** Hard impacts; dropped when nobody reads them. */
    val hits = Chan<Hit>(64)

    /** Asks for something; false when the queue is full. */
    fun send(c: Command): Boolean = commands.trySend(c)

    /**
     * Ticks until [ctx] is done. [onSnapshot] runs in the simulation's goroutine after new snapshots and must not
     * block. An exception ends the simulation and goes to [onFailure].
     */
    fun start(ctx: Context, onFailure: (Throwable) -> Unit = { throw it }, onSnapshot: () -> Unit = {}) {
        go {
            defer { snapshots.close() }
            try {
                run(ctx, onSnapshot)
            } catch (e: Throwable) {
                onFailure(e)
            }
        }
    }

    private fun run(ctx: Context, onSnapshot: () -> Unit) {
        val dt = 1.0 / arena.ticksPerSecond
        val period = 1.seconds / arena.ticksPerSecond
        val ticker = newTicker(period)
        defer { ticker.stop() }
        val game = Game(arena)
        var due = clock() // the moment of the next tick
        publish(game.snapshot(due))
        onSnapshot()
        while (true) {
            if (!game.busy) {
                // Everything rests: no ticks, no snapshots, no CPU until a command comes.
                ticker.stop()
                select {
                    onDone(ctx) { return }
                    onReceive(commands) { c -> game.handle(c) }
                }
                ticker.reset(period)
                due = clock()
            }
            select {
                onDone(ctx) { return }
                onReceive(commands) { c -> game.handle(c) }
                onTick(ticker) {
                    var burst = 0
                    while (due <= clock()) {
                        if (burst == MAX_BURST) {
                            due = clock()
                            break
                        }
                        tick(game, due)
                        due += dt
                        burst++
                    }
                    if (burst > 0) onSnapshot()
                }
            }
        }
    }

    private fun tick(game: Game, at: Double) {
        val begin = now()
        game.tick()
        for (h in game.hits) select { // send without blocking: a hit is dropped when the channel is full
            onSend(hits, h) { }
            default { }
        }
        publish(game.snapshot(at, since(begin).nanoseconds() / 1000.0))
    }

    /** Makes room by dropping the oldest snapshot. This goroutine is the only sender, so there is room afterwards. */
    private fun publish(s: Snapshot) {
        if (snapshots.trySend(s)) return
        select { // receive without blocking
            onReceive(snapshots) { }
            default { }
        }
        snapshots.send(s)
    }
}
