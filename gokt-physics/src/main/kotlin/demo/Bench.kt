package demo

import physics.engine.*
import physics.sim.*
import physics.world.*
import go.runtime.MemStats
import go.runtime.readMemStats
import go.time.now
import go.time.since

private const val TICKS = 1200

/** Ten-floor towers side by side; every quarter of a second one box is kicked, and no body may sleep. */
private fun towers(bodies: Int): World {
    val world = World(0 y -9.81, Bounds(-1000.0, 1000.0, -100.0, 100.0))
    world.add(Body(Box(500.0, 0.5), 0 y -0.5, fixed = true))
    for (i in 0 until bodies) {
        world.add(Body(Box(0.5, 0.5), (i / 10 * 1.01) y (i % 10 + 0.5), surface = Surface(density = 0.6)))
    }
    return world
}

fun bench() {
    println("bodies  ticks/s   us/tick  allocs/tick  bytes/tick  contacts")
    for (n in listOf(50, 200, 500)) {
        val world = towers(n)
        repeat(60) { world.step(1.0 / 120.0) }
        val before = MemStats()
        val after = MemStats()
        readMemStats(before)
        val start = now()
        repeat(TICKS) { tick ->
            for (b in world.bodies) b.wake()
            if (tick % 30 == 0) world.bodies[1 + tick / 30 * 10 % n].velocity = 3 y 2
            world.step(1.0 / 120.0)
        }
        val seconds = since(start).seconds()
        readMemStats(after)
        println(
            pad(n.toString(), 6) + pad(fixed(TICKS / seconds, 0), 9) + pad(fixed(seconds * 1e6 / TICKS, 1), 10) +
                pad(fixed((after.mallocs - before.mallocs).toDouble() / TICKS, 2), 13) +
                pad(fixed((after.totalAlloc - before.totalAlloc).toDouble() / TICKS, 0), 12) + pad(world.contactCount.toString(), 10),
        )
    }
}

private fun pad(s: String, width: Int): String = s.padStart(width)
