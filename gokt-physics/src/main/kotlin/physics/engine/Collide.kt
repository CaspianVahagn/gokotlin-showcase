package physics.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Contacts are kept while two shapes are at most this far apart (metres): a resting contact must not flicker. */
internal const val MARGIN = 0.02

/** One axis must separate two boxes better than another by this much to replace it, so equal axes do not alternate. */
private const val AXIS_PREFERENCE = 0.0005

/** Where two shapes touch. [gap] is negative while they overlap; [id] names the features, so the next pass finds the point again. */
value class Touch(val at: Vec2, val gap: Double, val id: Int)

/** The result of the narrow phase: up to two touching points and the [normal] from body a to body b. */
class Manifold {
    var normal: Vec2 = Vec2.ZERO
    var count: Int = 0
    val points: Array<Touch> = Array(2) { Touch(Vec2.ZERO, 0.0, 0) }

    fun add(t: Touch) {
        if (t.gap > MARGIN) return
        points[count] = t
        count++
    }
}

/** Fills [m] with the contact of [a] and [b]; `count` is 0 when they are apart. */
fun collide(a: Body, b: Body, m: Manifold) {
    m.count = 0
    val sa = a.shape
    val sb = b.shape
    when (sa) {
        is Circle -> when (sb) {
            is Circle -> circles(a.pos, sa.radius, b.pos, sb.radius, m)
            is Box -> {
                boxCircle(b, sb, a.pos, sa.radius, m)
                m.normal = -m.normal
            }
        }
        is Box -> when (sb) {
            is Circle -> boxCircle(a, sa, b.pos, sb.radius, m)
            is Box -> boxes(a, sa, b, sb, m)
        }
    }
}

private fun circles(ca: Vec2, ra: Double, cb: Vec2, rb: Double, m: Manifold) {
    val d = cb - ca
    val dist = d.length
    m.normal = if (dist > 1e-9) d * (1.0 / dist) else Vec2.UP
    val gap = dist - ra - rb
    m.add(Touch(ca + m.normal * (ra + gap / 2.0), gap, 0))
}

private fun boxCircle(body: Body, box: Box, centre: Vec2, radius: Double, m: Manifold) {
    val c = body.rot.unturn(centre - body.pos)
    val nearest = Vec2(max(-box.hw, min(c.x, box.hw)), max(-box.hh, min(c.y, box.hh)))
    val d = c - nearest
    val dist = d.length
    val local: Vec2
    val gap: Double
    if (dist > 1e-9) {
        local = d * (1.0 / dist)
        gap = dist - radius
    } else {
        // The centre is inside the box: leave through the nearest face.
        val gx = abs(c.x) - box.hw
        val gy = abs(c.y) - box.hh
        local = if (gx > gy) Vec2(sign(c.x), 0.0) else Vec2(0.0, sign(c.y))
        gap = max(gx, gy) - radius
    }
    m.normal = body.rot.turn(local)
    m.add(Touch(centre - m.normal * (radius + gap / 2.0), gap, 0))
}

/**
 * Two boxes by the separating axis theorem: of the four face directions, the one with the largest gap is the
 * reference; the facing side of the other box, clipped to the width of the reference face, gives up to two points.
 */
private fun boxes(a: Body, sa: Box, b: Body, sb: Box, m: Manifold) {
    val d = b.pos - a.pos
    val inA = a.rot.unturn(d)
    val inB = b.rot.unturn(d)
    val c = abs(a.rot.xAxis dot b.rot.xAxis)
    val s = abs(a.rot.xAxis cross b.rot.xAxis)

    var gap = abs(inA.x) - sa.hw - (c * sb.hw + s * sb.hh)
    var axis = 0
    val ay = abs(inA.y) - sa.hh - (s * sb.hw + c * sb.hh)
    if (ay > gap + AXIS_PREFERENCE) {
        gap = ay
        axis = 1
    }
    val bx = abs(inB.x) - sb.hw - (c * sa.hw + s * sa.hh)
    if (bx > gap + AXIS_PREFERENCE) {
        gap = bx
        axis = 2
    }
    val by = abs(inB.y) - sb.hh - (s * sa.hw + c * sa.hh)
    if (by > gap + AXIS_PREFERENCE) {
        gap = by
        axis = 3
    }
    if (gap > MARGIN) return

    if (axis < 2) {
        clip(a, sa, inA, b, sb, axis == 0, axis, m)
    } else {
        clip(b, sb, -inB, a, sa, axis == 2, axis, m)
        m.normal = -m.normal
    }
}

/** The contact on the face of [ref] that looks along x ([alongX]) or y towards [inc]; [towards] is the way to inc in ref's frame. */
private fun clip(ref: Body, r: Box, towards: Vec2, inc: Body, i: Box, alongX: Boolean, axis: Int, m: Manifold) {
    val side = if (alongX) sign(towards.x) else sign(towards.y)
    val n = (if (alongX) ref.rot.xAxis else ref.rot.yAxis) * side
    val t = n.left
    val depth = if (alongX) r.hw else r.hh
    val width = if (alongX) r.hh else r.hw

    // The side of inc that faces ref: its outward normal is the closest to -n.
    val back = -inc.rot.unturn(n)
    val onX = abs(back.x) > abs(back.y)
    val s = if (onX) sign(back.x) else sign(back.y)
    val p = inc.pos + inc.rot.turn(if (onX) Vec2(s * i.hw, -i.hh) else Vec2(-i.hw, s * i.hh)) - ref.pos
    val q = inc.pos + inc.rot.turn(if (onX) Vec2(s * i.hw, i.hh) else Vec2(i.hw, s * i.hh)) - ref.pos

    // Along the face: from the low end (0) to the high end (1), cut at the edges of the reference face.
    val pLow = (p dot t) < (q dot t)
    val low = if (pLow) p else q
    val high = if (pLow) q else p
    val from = low dot t
    val to = high dot t
    if (from > width || to < -width) return
    val span = to - from
    val edge = high - low
    val lowCut = if (from < -width) low + edge * ((-width - from) / span) else low
    val highCut = if (to > width) low + edge * ((width - from) / span) else high

    m.normal = n
    val feature = (((axis * 2 + (if (side > 0.0) 1 else 0)) * 2 + (if (onX) 1 else 0)) * 2 + (if (s > 0.0) 1 else 0)) * 2
    val lowGap = (lowCut dot n) - depth
    val highGap = (highCut dot n) - depth
    m.add(Touch(ref.pos + lowCut - n * (lowGap / 2.0), lowGap, feature))
    m.add(Touch(ref.pos + highCut - n * (highGap / 2.0), highGap, feature + 1))
}

private fun sign(v: Double): Double = if (v < 0.0) -1.0 else 1.0
