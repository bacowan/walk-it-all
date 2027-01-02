package dev.walkitall.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Finds roads that run alongside each other and that nobody would walk separately:
 * - the two sides of a divided road, which OpenStreetMap draws as separate one-way ways;
 * - a path or street so close to another that GPS can't tell which was walked.
 *
 * [ways] should include everything within [REACH] of the roads of interest.
 */
class ParallelRoads(private val ways: Collection<Way>) {
    private val kx = METERS_PER_DEGREE * cos(Math.toRadians(ways.firstOrNull()?.lat?.get(0) ?: 0.0))
    private val sides by lazy { Index(ways.filter { it.oneway != 0 }) }

    /** The stretches of [way] that have the road's other side next to them. */
    fun divided(way: Way): Intervals = if (way.oneway == 0) Intervals.EMPTY else alongside(way, sides, Rule.SIDES) { _, _ -> true }

    /** What walking [covered] also covers, apart from [covered] itself. */
    fun alsoCovered(covered: Map<Long, Intervals>): Map<Long, Intervals> {
        val close = spread(covered, Rule.CLOSE)
        // In this order, a path beside a divided road covers both its sides, but a road doesn't
        // cover a path beyond its other side.
        val sides = spread(covered.toMutableMap().also { m -> close.forEach { (w, i) -> m.merge(w, i, Intervals::plus) } }, Rule.SIDES)
        return HashMap(close).also { m -> sides.forEach { (w, i) -> m.merge(w, i, Intervals::plus) } }
    }

    private fun spread(covered: Map<Long, Intervals>, rule: Rule): Map<Long, Intervals> {
        val index = Index(ways.filter { it.id in covered })
        return ways.associate { w -> w.id to alongside(w, index, rule) { other, at -> at in covered.getValue(other.id) } }.filterValues { !it.isEmpty }
    }

    /** How far apart [a] and [b] may be as sides of one road, or 0 if they are not that. */
    private fun sideReach(a: Way, b: Way): Double = when {
        a.oneway == 0 || b.oneway == 0 -> 0.0
        // A name or number in common is good evidence, even with a motorway or a park in between.
        a.name != null && b.name != null -> if (a.name == b.name) REACH else 0.0
        a.ref != null && b.ref != null -> if (a.ref == b.ref) REACH else 0.0
        // Back streets are often nameless, and one-way in turns: those are different streets.
        else -> if (a.kind == b.kind && a.kind in MAIN) NAMELESS_REACH else 0.0
    }

    /** Back streets can be as little as 20 m apart, with a row of houses in between. */
    private fun closeReach(a: Way, b: Way): Double = if (isPath(a) || isPath(b)) PATH_REACH else STREET_REACH

    private fun isPath(w: Way) = w.kind in RoadFilter.paths || w.kind == "cycleway"

    private fun cell(m: Double) = floor(m / REACH).toInt()

    private enum class Rule { SIDES, CLOSE }

    private class Segment(val way: Way, val i: Int)

    /** Finds segments by place. */
    private inner class Index(ways: Collection<Way>) {
        private val grid = HashMap<Pair<Int, Int>, ArrayList<Segment>>()

        init {
            for (w in ways) for (i in 0 until w.size - 1) {
                val x1 = cell(w.lon[i] * kx); val x2 = cell(w.lon[i + 1] * kx)
                val y1 = cell(w.lat[i] * METERS_PER_DEGREE); val y2 = cell(w.lat[i + 1] * METERS_PER_DEGREE)
                for (x in minOf(x1, x2)..maxOf(x1, x2)) for (y in minOf(y1, y2)..maxOf(y1, y2)) {
                    grid.getOrPut(x to y) { ArrayList() } += Segment(w, i)
                }
            }
        }

        fun near(x: Double, y: Double): List<Segment> = buildList {
            for (cx in cell(x) - 1..cell(x) + 1) for (cy in cell(y) - 1..cell(y) + 1) grid[cx to cy]?.let(::addAll)
        }
    }

    /** The stretches of [w] for which some point straight across, on a road that fits [rule], satisfies [test]. */
    private fun alongside(w: Way, index: Index, rule: Rule, test: (Way, Double) -> Boolean): Intervals {
        val n = ceil(w.length / STEP).toInt()
        val step = w.length / n
        val out = ArrayList<Double>()
        for (k in 0 until n) if (across(w, (k + 0.5) * step, index, rule, test)) { out += k * step; out += (k + 1) * step }
        return if (out.isEmpty()) Intervals.EMPTY else Intervals.of(out.toDoubleArray()).tidied(w.length)
    }

    private fun across(w: Way, at: Double, index: Index, rule: Rule, test: (Way, Double) -> Boolean): Boolean {
        val i = w.segmentAt(at)
        val p = w.pointAt(at)
        val x = p.lon * kx
        val y = p.lat * METERS_PER_DEGREE
        val dx = (w.lon[i + 1] - w.lon[i]) * kx
        val dy = (w.lat[i + 1] - w.lat[i]) * METERS_PER_DEGREE
        val len = hypot(dx, dy)
        for (s in index.near(x, y)) {
            val o = s.way
            val limit = if (o.id == w.id) 0.0 else if (rule == Rule.SIDES) sideReach(w, o) else closeReach(w, o)
            if (limit == 0.0) continue
            val ax = o.lon[s.i] * kx - x
            val ay = o.lat[s.i] * METERS_PER_DEGREE - y
            val bx = (o.lon[s.i + 1] - o.lon[s.i]) * kx
            val by = (o.lat[s.i + 1] - o.lat[s.i]) * METERS_PER_DEGREE
            val length = hypot(bx, by)
            if (length == 0.0) continue
            val turn = (dx * bx + dy * by) / (len * length)
            // Sides of one road carry traffic in opposite directions.
            if (if (rule == Rule.SIDES) turn * w.oneway * o.oneway > -MIN_COS else abs(turn) < MIN_COS) continue
            val t = (-(ax * bx + ay * by) / (length * length)).coerceIn(0.0, 1.0)
            val ox = ax + t * bx
            val oy = ay + t * by
            val offset = hypot(ox, oy)
            // Across the road, and not further along it. Bends make this a little slanted.
            if (offset > limit || abs(ox * dx + oy * dy) / len > 1 + offset * MAX_SLANT) continue
            if (test(o, o.along[s.i] + t * (o.along[s.i + 1] - o.along[s.i]))) return true
        }
        return false
    }

    companion object {
        const val REACH = 90.0
        private const val NAMELESS_REACH = 50.0
        private const val PATH_REACH = 20.0
        private const val STREET_REACH = 15.0
        private const val STEP = 5.0
        private const val MAX_SLANT = 0.35
        private val MIN_COS = cos(Math.toRadians(30.0))
        private val MAIN = setOf("trunk", "primary", "secondary", "tertiary")
    }
}
