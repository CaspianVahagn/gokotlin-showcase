package demo

import gokotlin.concurrent.seconds
import physics.engine.y
import physics.world.*

/** The game: a cannon on the left, stacks to knock off a platform on the right. */
val arena = world {
    gravity = 0 y -9.81
    bounds(-30.m..40.m, -14.m..40.m)

    val wood = material { density = 0.6; friction = 0.6; bounce = 0.05; color = 0xD8A25E }
    val pine = material { density = 0.45; friction = 0.6; bounce = 0.05; color = 0xE8C48A }
    val stone = material { density = 1.1; friction = 0.6; color = 0x8A94A6 }
    val iron = material { density = 5.0; friction = 0.4; bounce = 0.15; color = 0x3B4252 }
    val slate = material { friction = 0.8; color = 0x59647A }

    platform(slate box 13.m x 0.6.m) { at(10.m, 0.m) }
    platform(slate box 4.m x 0.6.m) { at(-12.m, -0.3.m) }

    cannon(iron ball 0.4.m) {
        at(-12.m, 0.9.m)
        speed = 9.mps..34.mps
        chargeTime = 1.2.seconds
        maxBalls = 6
    }

    level("Pyramid") { pyramid(rows = 7) { wood box 1.m } }

    level("Towers") {
        for (i in -1..1) tower(floors = 6, at = 3.8.m * i) { oneOf(wood, pine) box (1.m..1.8.m).random() x 0.8.m }
    }

    level("Wall") { wall(columns = 4, rows = 8) { oneOf(stone, wood) box 1.5.m x 0.6.m } }

    level("Temple") {
        stack {
            repeat(3) { floor ->
                course(4 - floor, gap = 1.6.m) { stone box 0.5.m x 1.8.m }
                course(1) { pine box (8.m + -2.1.m * floor) x 0.4.m }
            }
            course(3, gap = 0.4.m) { wood box 0.7.m }
            course(1) { iron ball 0.45.m }
        }
    }

    onRemoved { if (it.role == Role.TARGET) score += 1 }
    clearedWhen { standing <= 2 }
}
