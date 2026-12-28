package physics

import go.time.now
import go.time.since

/** A clock that starts at 0 now and gives the seconds. */
fun stopwatch(): () -> Double {
    val start = now()
    return { since(start).seconds() }
}
