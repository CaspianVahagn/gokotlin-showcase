package demo

import physics.engine.*
import physics.sim.*
import physics.ui.*
import physics.world.Role
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

private val SKY = Color(0xE9EEF4)
private val HILL = Color(0xD9E1EA)
private val INK = Color(0x2E3440)
private val ACCENT = Color(0xC8553D)
private val PAPER = Color(0xFFFFFF, 0.82)
val THEME = Theme(ink = INK, quiet = Color(0x7A8496), accent = ACCENT, paper = PAPER)

/** The part of the world that the window shows at least. */
private val VISIBLE = Bounds(left = -17.0, right = 19.5, bottom = -6.0, top = 14.5)

/**
 * The picture shows the world so many ticks late. Between the ticks it needs the one before and the one after the
 * moment shown, and a tick may come late by a few milliseconds.
 */
const val DELAY_TICKS = 2

/** The points of a ball's trail, one for every second tick. */
private const val TRAIL = 45

/** Closer to the cannon than this (metres) the mouse turns it less, so that it never jumps from one end to the other. */
private const val NEAR = 1.0
private const val RING_SECONDS = 0.35

private class Ring(val hit: Hit, val born: Double)

/**
 * What the player sees and does. It keeps the snapshots to be shown, the aim and the charge; [clock] gives the
 * seconds and is the clock of the snapshots, [fire] takes the shots. It never touches the engine.
 */
class View(private val clock: () -> Double, private val fire: (Fire) -> Unit) {
    private val gun = arena.gun
    private val timeline = Timeline(arena.ticksPerSecond)
    private val trails = mutableMapOf<Int, MutableList<Vec2>>()
    private val rings = mutableListOf<Ring>()
    private var camera = Camera(VISIBLE, 1280.0, 720.0)
    var aim: Double = 0.35
        private set
    private var pressedAt = -1.0

    /** The time of the world in the picture. */
    private val worldTime: Double get() = clock() - DELAY_TICKS.toDouble() / arena.ticksPerSecond

    /** The snapshot in the picture. */
    val shown: Snapshot? get() = timeline.shown
    val dropped: Int get() = timeline.dropped
    val animated: Boolean get() = charging || rings.isNotEmpty() || timeline.goesOnAfter(worldTime)

    val charging: Boolean get() = pressedAt >= 0.0
    var lastShot: Fire? = null
        private set

    /** The ticks that came since these were set to 0, and the longest one in microseconds. */
    var ticks = 0
    var longestTick = 0.0

    /** More rows for the panel at the top right; the numbers of F3. */
    var numbers: (Panel.() -> Unit)? = null

    /** How far the shot is charged, 0 to 1. */
    val charge: Double get() = if (pressedAt < 0.0) 0.0 else min((clock() - pressedAt) / gun.chargeTime.seconds(), 1.0)

    /** Takes the next snapshot; it is shown when its time has come. */
    fun show(s: Snapshot) {
        timeline.add(s)
        ticks++
        longestTick = max(longestTick, s.tickMicros)
    }

    /** Lengthens the trails of the balls by the places of a snapshot that is over. */
    private fun follow(s: Snapshot) {
        if (s.tick % 2 != 0) return
        val balls = s.pieces.filter { it.role == Role.BALL }
        for (b in balls) {
            val trail = trails.getOrPut(b.id) { mutableListOf() }
            if (!b.asleep) trail.add(b.pos)
            if (trail.size > TRAIL || b.asleep && trail.isNotEmpty()) trail.removeAt(0)
        }
        for (id in trails.keys.toList()) if (balls.none { it.id == id }) trails.remove(id)
    }

    fun show(h: Hit) { rings.add(Ring(h, clock())) }

    /** Turns the cannon to the mouse. Behind the cannon the mouse counts as just before it. */
    fun aimAt(px: Vec2) {
        val d = camera.toWorld(px) - gun.pos
        turnTo(atan2(d.y, max(d.x, NEAR)))
    }

    fun turnTo(angle: Double) { aim = max(-0.4, min(angle, 1.45)) }

    fun press() { pressedAt = clock() }

    /** Fires, and returns the shot; null when nothing was charged. */
    fun release(): Fire? {
        if (!charging) return null
        val shot = Fire(aim, charge)
        cancel()
        lastShot = shot
        fire(shot)
        return shot
    }

    /** Lets go without a shot. */
    fun cancel() { pressedAt = -1.0 }

    /** The speed (m/s) that a shot with [charge] has. */
    fun speedOf(charge: Double): Double = gun.speed.at(charge)

    fun draw(pen: Pen) = with(pen) {
        camera = Camera(VISIBLE, width, height)
        clear(SKY)
        val now = clock()
        timeline.advance(worldTime) { follow(it) }
        val s = shown ?: return@with
        val t = timeline.share
        through(camera) {
            layer { hills() }
            layer { pillars(); tracks(s, t) }
            layer { for (p in s.pieces) piece(p, t) }
            layer { impacts(now); aimDots(); barrel(); chargeBar() }
            layer { wheel() }
        }
        layer { aimText(); hud(s) }
    }

    private fun Pen.hills() {
        circle(-9.0, -26.0, 24.0, fill = HILL.fade(0.7))
        circle(14.0, -34.0, 33.0, fill = HILL)
    }

    private fun Pen.pillars() {
        for (p in arena.scenery) {
            val w = p.brick.width * 0.12
            rect(p.body.pos.x - w / 2.0, -40.0, w, 40.0 + p.body.pos.y, fill = Color(p.brick.material.color).mix(SKY, 0.55))
        }
    }

    private fun Pen.tracks(s: Snapshot, t: Double) {
        for (p in s.pieces) {
            val trail = trails[p.id] ?: continue
            for (i in 1..trail.size) {
                val age = i / TRAIL.toDouble()
                val to = if (i < trail.size) trail[i] else p.posAt(t)
                line(trail[i - 1], to, stroke = INK.fade(0.25 * age), line = 0.3 * age)
            }
        }
    }

    private fun Pen.piece(p: PieceView, t: Double) {
        val base = Color(p.color)
        val body = (if (p.asleep) base.mix(SKY, 0.18) else base).mix(ACCENT, if (p.role == Role.SCENERY) 0.0 else p.glow * 0.75)
        val edge = body.mix(INK, 0.45)
        place(p.posAt(t), p.angleAt(t)) {
            when (val shape = p.shape) {
                is Box -> rect(-shape.hw, -shape.hh, shape.hw * 2.0, shape.hh * 2.0, fill = body, stroke = edge, line = 0.05)
                is Circle -> {
                    circle(0.0, 0.0, shape.radius, fill = body, stroke = edge, line = 0.05)
                    line(Vec2.ZERO, Vec2(shape.radius * 0.7, 0.0), stroke = body.mix(SKY, 0.6), line = 0.07)
                }
            }
        }
    }

    private fun Pen.impacts(now: Double) {
        rings.removeAll { now - it.born > RING_SECONDS }
        for (r in rings) {
            val age = (now - r.born) / RING_SECONDS
            circle(r.hit.at.x, r.hit.at.y, 0.3 + age * r.hit.speed * 0.05, stroke = ACCENT.fade(0.6 * (1.0 - age)), line = 0.08)
        }
    }

    /** Where the ball would fly with the present charge. */
    private fun Pen.aimDots() {
        val v = rotation(aim).xAxis
        val start = gun.pos + v * gun.barrel.v
        val speed = gun.speed.at(charge)
        for (i in 1..9) {
            val s = i * 0.09
            val p = start + v * (speed * s) + arena.gravity * (0.5 * s * s)
            circle(p.x, p.y, 0.09, fill = INK.fade(0.45 - i * 0.04))
        }
    }

    private fun Pen.barrel() {
        val barrel = gun.barrel.v
        place(gun.pos, aim) {
            rect(-0.7, -0.45, barrel + 0.7, 0.9, fill = INK, round = 0.18)
            rect(barrel - 0.25, -0.55, 0.3, 1.1, fill = INK.mix(SKY, 0.2), round = 0.08)
        }
    }

    /** The charge as a bar over the cannon. */
    private fun Pen.chargeBar() {
        if (charge == 0.0) return
        val x = gun.pos.x - 1.3
        val y = gun.pos.y + 1.9
        rect(x, y, 2.6, 0.32, fill = INK.fade(0.18), round = 0.16)
        rect(x, y, max(2.6 * charge, 0.32), 0.32, fill = ACCENT, round = 0.16)
    }

    /** What a shot would be now: speed and angle, above the cannon. */
    private fun Pen.aimText() {
        val at = camera.toScreen(gun.pos + Vec2(0.0, 2.7))
        text("${fixed(speedOf(charge), 0)} m/s   ${fixed(degrees(aim), 0)}°", at.x, at.y, if (charging) ACCENT else INK, size = 16.0, align = Align.CENTER, bold = true)
    }

    private fun Pen.wheel() {
        circle(gun.pos.x, gun.pos.y - 0.35, 0.55, fill = Color(0x8C6A4A), stroke = INK, line = 0.09)
        circle(gun.pos.x, gun.pos.y - 0.35, 0.12, fill = INK)
    }

    private fun Pen.hud(s: Snapshot) {
        panel(Corner.TOP_LEFT, THEME, minWidth = 170.0) {
            title(s.level)
            stat("level", "${s.levelNumber} / ${arena.levels.size}")
            stat("standing", s.standing)
            stat("score", s.score)
            stat("shots", s.shots)
        }
        panel(Corner.TOP_RIGHT, THEME, minWidth = 130.0) {
            stat("bodies", s.pieces.size)
            val rows = numbers
            if (rows != null) rows() else hint("F3 shows the numbers")
        }
        panel(Corner.BOTTOM_LEFT, THEME) {
            hint("hold the mouse button: a longer hold is a faster shot")
            hint("N next level    R restart    Esc quit")
        }
        if (s.cleared) text("Cleared", width / 2.0, height * 0.3, INK, size = 44.0, align = Align.CENTER, bold = true)
    }
}
