package dev.walkitall.core

import java.util.PriorityQueue
import kotlin.math.cos
import kotlin.math.floor

/** Ways cut at their junctions, with a spatial index for finding what lies near a point. */
class RoadGraph(ways: Collection<Way>) {
    /** The stretch of [way] between two junctions; [a] and [b] are the junctions at [from] and [to]. */
    class Edge(val way: Way, val a: Int, val b: Int, val from: Double, val to: Double)

    /** A point on an edge, [at] metres along its way and [offset] metres from the GPS reading. */
    class Candidate(val edge: Edge, val at: Double, val offset: Double)

    class Hop(val edge: Edge, val from: Double, val to: Double)

    private val edges = ArrayList<Edge>()
    private val adjacent = ArrayList<ArrayList<Int>>()
    private val grid = HashMap<Long, ArrayList<IntArray>>()
    private val cosLat = cos(Math.toRadians(ways.firstOrNull()?.lat?.get(0) ?: 0.0))

    init {
        val uses = HashMap<Long, Int>()
        for (w in ways) for ((i, n) in w.nodes.withIndex()) {
            uses.merge(n, if (i == 0 || i == w.size - 1) 2 else 1, Int::plus)
        }
        val vertex = HashMap<Long, Int>()
        fun vertexOf(node: Long) = vertex.getOrPut(node) { adjacent.add(ArrayList()); adjacent.size - 1 }
        for (w in ways) {
            var start = 0
            for (i in 1 until w.size) if (uses.getValue(w.nodes[i]) > 1) {
                val e = Edge(w, vertexOf(w.nodes[start]), vertexOf(w.nodes[i]), w.along[start], w.along[i])
                val id = edges.size
                edges += e
                adjacent[e.a].add(id)
                if (e.b != e.a) adjacent[e.b].add(id)
                for (s in start until i) index(id, w, s)
                start = i
            }
        }
    }

    private fun gx(lon: Double) = floor(lon * cosLat * METERS_PER_DEGREE / GRID).toInt()
    private fun gy(lat: Double) = floor(lat * METERS_PER_DEGREE / GRID).toInt()
    private fun key(x: Int, y: Int) = (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)

    private fun index(edge: Int, w: Way, s: Int) {
        val x1 = gx(w.lon[s]); val x2 = gx(w.lon[s + 1])
        val y1 = gy(w.lat[s]); val y2 = gy(w.lat[s + 1])
        for (x in minOf(x1, x2)..maxOf(x1, x2)) for (y in minOf(y1, y2)..maxOf(y1, y2)) {
            grid.getOrPut(key(x, y)) { ArrayList(4) }.add(intArrayOf(edge, s))
        }
    }

    /** The nearest point on each edge within [radius] metres (at most the grid size), nearest first. */
    fun near(lat: Double, lon: Double, radius: Double, limit: Int): List<Candidate> {
        val best = HashMap<Int, Candidate>()
        for (x in gx(lon) - 1..gx(lon) + 1) for (y in gy(lat) - 1..gy(lat) + 1) {
            for ((id, s) in grid[key(x, y)] ?: continue) {
                val e = edges[id]
                val w = e.way
                val ax = (w.lon[s] - lon) * cosLat * METERS_PER_DEGREE
                val ay = (w.lat[s] - lat) * METERS_PER_DEGREE
                val dx = (w.lon[s + 1] - w.lon[s]) * cosLat * METERS_PER_DEGREE
                val dy = (w.lat[s + 1] - w.lat[s]) * METERS_PER_DEGREE
                val len2 = dx * dx + dy * dy
                val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
                val d = Math.hypot(ax + t * dx, ay + t * dy)
                if (d <= radius && d < (best[id]?.offset ?: Double.MAX_VALUE)) {
                    best[id] = Candidate(e, w.along[s] + t * (w.along[s + 1] - w.along[s]), d)
                }
            }
        }
        return best.values.sortedBy { it.offset }.take(limit)
    }

    /** Shortest walks from one candidate, explored out to a maximum distance. */
    inner class Search(private val origin: Candidate, private val limit: Double) {
        private val dist = HashMap<Int, Double>()
        private val via = HashMap<Int, Int>() // vertex -> edge it was reached by; absent at the first vertex

        init {
            val queue = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
            val done = HashSet<Int>()
            fun offer(v: Int, d: Double, edge: Int?) {
                if (d <= limit && d < (dist[v] ?: Double.MAX_VALUE)) {
                    dist[v] = d
                    if (edge == null) via.remove(v) else via[v] = edge
                    queue += d to v
                }
            }
            offer(origin.edge.a, origin.at - origin.edge.from, null)
            offer(origin.edge.b, origin.edge.to - origin.at, null)
            while (queue.isNotEmpty()) {
                val (d, v) = queue.poll()
                if (!done.add(v)) continue
                for (id in adjacent[v]) {
                    val e = edges[id]
                    offer(if (e.a == v) e.b else e.a, d + e.to - e.from, id)
                }
            }
        }

        fun distanceTo(c: Candidate): Double? {
            val direct = if (c.edge === origin.edge) Math.abs(c.at - origin.at) else null
            val a = dist[c.edge.a]?.plus(c.at - c.edge.from)
            val b = dist[c.edge.b]?.plus(c.edge.to - c.at)
            return listOfNotNull(direct, a, b).minOrNull()
        }

        /** The stretches walked to reach [c]. */
        fun pathTo(c: Candidate): List<Hop> {
            val total = distanceTo(c) ?: return emptyList()
            if (c.edge === origin.edge && total == Math.abs(c.at - origin.at)) {
                return listOf(Hop(c.edge, origin.at, c.at))
            }
            val out = ArrayList<Hop>()
            var v: Int
            if (dist[c.edge.a]?.plus(c.at - c.edge.from) == total) {
                v = c.edge.a
                out += Hop(c.edge, c.edge.from, c.at)
            } else {
                v = c.edge.b
                out += Hop(c.edge, c.at, c.edge.to)
            }
            while (true) {
                val e = edges[via[v] ?: break]
                out += Hop(e, e.from, e.to)
                v = if (e.a == v) e.b else e.a
            }
            // v is now the end of the origin's edge that the walk left by. On a loop both ends are one vertex.
            val end = when {
                origin.edge.a != origin.edge.b -> if (v == origin.edge.a) origin.edge.from else origin.edge.to
                origin.at - origin.edge.from <= origin.edge.to - origin.at -> origin.edge.from
                else -> origin.edge.to
            }
            out += Hop(origin.edge, origin.at, end)
            return out
        }
    }

    companion object {
        /** Grid size in metres, and so the largest search radius. */
        const val GRID = 50.0
    }
}
