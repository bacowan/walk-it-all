package dev.walkitall.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Finds main roads that pass over or under a junction with no room for walkers. OpenStreetMap often
 * doesn't say so in their tags, but the layout does: a street-level road runs alongside for the
 * traffic that turns off, and that is where people walk. A bridge over a river has no such road.
 */
internal object Overpasses {
    class Road(val way: Way, tags: Map<String, String>) {
        private val highway = tags["highway"]
        val isStreet = highway in RoadFilter.streets || highway in RoadFilter.ramps
        val raised = tags["bridge"].let { it != null && it != "no" } || tags["tunnel"].let { it != null && it != "no" }
        val suspect = highway in setOf("trunk", "primary", "secondary") && !RoadFilter.welcomesWalkers(tags)

        /** 1 or -1 for traffic along or against the way's direction, and 0 for both. */
        val oneway = when (tags["oneway"]) {
            "yes", "true", "1" -> 1
            "-1", "reverse" -> -1
            else -> 0
        }
        val ends = listOf(way.nodes.first(), way.nodes.last())
    }

    private const val REACH = 40.0
    private const val MIN_ASIDE = 4.0
    private const val STEP = 10.0
    private const val MIN_SHARE = 0.6
    private val MIN_COS = cos(Math.toRadians(25.0))

    /** The ids of the [roads] to leave out. They should include slip roads, since those run beside overpasses too. */
    fun find(roads: List<Road>): Set<Long> {
        if (roads.none { it.suspect && it.raised }) return emptySet()
        val beside = Beside(roads.filter { it.isStreet && !it.raised })
        val out = HashSet<Long>()
        val reached = ArrayDeque<Long>()
        fun drop(r: Road) { if (out.add(r.way.id)) reached += r.ends }

        for (r in roads) if (r.suspect && r.raised && beside.share(r, sameDirection = false, out) >= MIN_SHARE) drop(r)

        // The slopes up to a bridge aren't part of it on the map. They differ from the ordinary road
        // further on in having a road beside them that carries traffic the same way.
        val slopes = HashMap<Long, ArrayList<Road>>()
        for (r in roads) if (r.suspect && !r.raised && r.oneway != 0) for (n in r.ends) slopes.getOrPut(n) { ArrayList() } += r
        while (reached.isNotEmpty()) for (r in slopes[reached.removeFirst()].orEmpty()) {
            if (r.way.id !in out && beside.share(r, sameDirection = true, out) >= MIN_SHARE) drop(r)
        }
        return out
    }

    /** Street-level roads, indexed by place. */
    private class Beside(ground: List<Road>) {
        private class Segment(val road: Road, val i: Int)

        private val grid = HashMap<Pair<Int, Int>, ArrayList<Segment>>()
        private val kx = METERS_PER_DEGREE * cos(Math.toRadians(ground.firstOrNull()?.way?.lat?.get(0) ?: 0.0))

        init {
            for (r in ground) for (i in 0 until r.way.size - 1) {
                val w = r.way
                val xs = listOf(cell(w.lon[i] * kx), cell(w.lon[i + 1] * kx))
                val ys = listOf(cell(w.lat[i] * METERS_PER_DEGREE), cell(w.lat[i + 1] * METERS_PER_DEGREE))
                for (x in xs.min()..xs.max()) for (y in ys.min()..ys.max()) grid.getOrPut(x to y) { ArrayList() } += Segment(r, i)
            }
        }

        private fun cell(m: Double) = floor(m / REACH).toInt()

        /** How much of [r] has a road beside it that is not in [ignored]. */
        fun share(r: Road, sameDirection: Boolean, ignored: Set<Long>): Double {
            val w = r.way
            var all = 0
            var hits = 0
            for (i in 0 until w.size - 1) {
                val dx = (w.lon[i + 1] - w.lon[i]) * kx
                val dy = (w.lat[i + 1] - w.lat[i]) * METERS_PER_DEGREE
                val len = hypot(dx, dy)
                if (len == 0.0) continue
                val n = maxOf(1, (len / STEP).toInt())
                for (k in 0 until n) {
                    val t = (k + 0.5) / n
                    all++
                    if (hasNeighbour(r, w.lon[i] * kx + t * dx, w.lat[i] * METERS_PER_DEGREE + t * dy, dx / len, dy / len, sameDirection, ignored)) hits++
                }
            }
            return if (all == 0) 0.0 else hits.toDouble() / all
        }

        private fun hasNeighbour(
            r: Road, x: Double, y: Double, ux: Double, uy: Double, sameDirection: Boolean, ignored: Set<Long>,
        ): Boolean {
            for (cx in cell(x) - 1..cell(x) + 1) for (cy in cell(y) - 1..cell(y) + 1) for (s in grid[cx to cy].orEmpty()) {
                val o = s.road
                if (o === r || o.way.id in ignored) continue
                val ax = o.way.lon[s.i] * kx
                val ay = o.way.lat[s.i] * METERS_PER_DEGREE
                val bx = o.way.lon[s.i + 1] * kx - ax
                val by = o.way.lat[s.i + 1] * METERS_PER_DEGREE - ay
                val len = hypot(bx, by)
                if (len == 0.0) continue
                val turn = (ux * bx + uy * by) / len
                if (sameDirection) {
                    if (o.oneway == 0 || turn * o.oneway * r.oneway < MIN_COS) continue
                } else if (abs(turn) < MIN_COS) continue
                // It must be level with this point and to the side: the same road further on is neither.
                val along = ((x - ax) * bx + (y - ay) * by) / len
                val aside = abs((x - ax) * by - (y - ay) * bx) / len
                if (along in 0.0..len && aside in MIN_ASIDE..REACH) return true
            }
            return false
        }
    }
}
