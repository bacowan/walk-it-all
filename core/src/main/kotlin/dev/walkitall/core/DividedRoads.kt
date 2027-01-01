package dev.walkitall.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Finds the two sides of divided roads, which OpenStreetMap draws as separate one-way ways. Each
 * counts for the other, since nobody walks a road twice to have walked it. [ways] should include
 * everything within [REACH] of the roads of interest.
 */
class DividedRoads(ways: Collection<Way>) {
    private class Segment(val way: Way, val i: Int)

    private val sides = ways.filter { it.oneway != 0 }
    private val kx = METERS_PER_DEGREE * cos(Math.toRadians(sides.firstOrNull()?.lat?.get(0) ?: 0.0))
    private val grid = HashMap<Pair<Int, Int>, ArrayList<Segment>>()

    init {
        for (w in sides) for (i in 0 until w.size - 1) {
            val x1 = cell(w.lon[i] * kx); val x2 = cell(w.lon[i + 1] * kx)
            val y1 = cell(w.lat[i] * METERS_PER_DEGREE); val y2 = cell(w.lat[i + 1] * METERS_PER_DEGREE)
            for (x in minOf(x1, x2)..maxOf(x1, x2)) for (y in minOf(y1, y2)..maxOf(y1, y2)) {
                grid.getOrPut(x to y) { ArrayList() } += Segment(w, i)
            }
        }
    }

    private fun cell(m: Double) = floor(m / REACH).toInt()

    /** The stretches of [way] that have the road's other side next to them. */
    fun divided(way: Way): Intervals = if (way.oneway == 0) Intervals.EMPTY else where(way) { _, _ -> true }

    /** What walking [covered] also covers on the other sides. */
    fun otherSides(covered: Map<Long, Intervals>): Map<Long, Intervals> {
        if (sides.none { it.id in covered }) return emptyMap()
        return sides.associate { w -> w.id to where(w) { other, at -> covered[other.id]?.contains(at) == true } }.filterValues { !it.isEmpty }
    }

    /** The stretches of [w] for which some point straight across satisfies [test]. */
    private fun where(w: Way, test: (Way, Double) -> Boolean): Intervals {
        val n = ceil(w.length / STEP).toInt()
        val step = w.length / n
        val out = ArrayList<Double>()
        for (k in 0 until n) if (across(w, (k + 0.5) * step, test)) { out += k * step; out += (k + 1) * step }
        return Intervals.of(out.toDoubleArray()).tidied(w.length)
    }

    private fun across(w: Way, at: Double, test: (Way, Double) -> Boolean): Boolean {
        val i = w.segmentAt(at)
        val p = w.pointAt(at)
        val x = p.lon * kx
        val y = p.lat * METERS_PER_DEGREE
        val dx = (w.lon[i + 1] - w.lon[i]) * kx
        val dy = (w.lat[i + 1] - w.lat[i]) * METERS_PER_DEGREE
        val len = hypot(dx, dy)
        for (cx in cell(x) - 1..cell(x) + 1) for (cy in cell(y) - 1..cell(y) + 1) for (s in grid[cx to cy].orEmpty()) {
            val o = s.way
            val reach = if (o.id == w.id) 0.0 else reach(w, o)
            if (reach == 0.0) continue
            val ax = o.lon[s.i] * kx - x
            val ay = o.lat[s.i] * METERS_PER_DEGREE - y
            val bx = (o.lon[s.i + 1] - o.lon[s.i]) * kx
            val by = (o.lat[s.i + 1] - o.lat[s.i]) * METERS_PER_DEGREE
            val length = hypot(bx, by)
            if (length == 0.0 || (dx * bx + dy * by) * w.oneway * o.oneway > -MIN_COS * len * length) continue
            val t = (-(ax * bx + ay * by) / (length * length)).coerceIn(0.0, 1.0)
            val ox = ax + t * bx
            val oy = ay + t * by
            val offset = hypot(ox, oy)
            // Across the road, and not further along it. Bends make this a little slanted.
            if (offset > reach || abs(ox * dx + oy * dy) / len > 1 + offset * MAX_SLANT) continue
            if (test(o, o.along[s.i] + t * (o.along[s.i + 1] - o.along[s.i]))) return true
        }
        return false
    }

    /** How far apart [a] and [b] may be as sides of one road, or 0 if they are different roads. */
    private fun reach(a: Way, b: Way): Double = when {
        // A name or number in common is good evidence, even with a motorway or a park in between.
        a.name != null && b.name != null -> if (a.name == b.name) REACH else 0.0
        a.ref != null && b.ref != null -> if (a.ref == b.ref) REACH else 0.0
        // Back streets are often nameless, and one-way in turns: those are different streets.
        else -> if (a.kind == b.kind && a.kind in MAIN) NAMELESS_REACH else 0.0
    }

    companion object {
        const val REACH = 90.0
        private const val NAMELESS_REACH = 50.0
        private const val STEP = 5.0
        private const val MAX_SLANT = 0.35
        private val MIN_COS = cos(Math.toRadians(30.0))
        private val MAIN = setOf("trunk", "primary", "secondary", "tertiary")
    }
}
