package dev.walkitall.core

import kotlin.math.abs

/**
 * Works out which roads a GPS track followed, using a hidden Markov model: each reading may belong
 * to any nearby road, and the sequence is preferred in which readings are close to their roads and
 * the distance walked along the roads agrees with the distance between readings. That keeps the
 * track on one street through noise, instead of hopping to whichever is nearest.
 */
object MapMatcher {
    private const val SIGMA = 8.0
    private const val BETA = 6.0
    private const val MIN_RADIUS = 25.0
    private const val MAX_CANDIDATES = 8

    private class State(val c: RoadGraph.Candidate, val cost: Double, val prev: State?, val search: RoadGraph.Search?)

    /** The covered stretches, by way id. */
    fun match(track: List<Fix>, graph: RoadGraph): Map<Long, Intervals> {
        val raw = HashMap<Long, ArrayList<Double>>()
        val lengths = HashMap<Long, Double>()

        fun finish(states: List<State>) {
            var s = states.minByOrNull { it.cost }
            while (s != null) {
                for (h in s.search?.pathTo(s.c).orEmpty()) {
                    lengths[h.edge.way.id] = h.edge.way.length
                    raw.getOrPut(h.edge.way.id) { ArrayList() }.apply { add(h.from); add(h.to) }
                }
                s = s.prev
            }
        }

        var states = emptyList<State>()
        var last: Fix? = null
        for (f in track) {
            val radius = (f.accuracy * 1.5).coerceIn(MIN_RADIUS, RoadGraph.GRID)
            val candidates = graph.near(f.lat, f.lon, radius, MAX_CANDIDATES)
            val p = last
            var next = emptyList<State>()
            if (p != null && states.isNotEmpty() && candidates.isNotEmpty()) {
                val straight = distance(p.lat, p.lon, f.lat, f.lon)
                val searches = states.map { it to graph.Search(it.c, straight * 2 + 60) }
                next = candidates.mapNotNull { c ->
                    var best: State? = null
                    for ((s, search) in searches) {
                        val d = search.distanceTo(c) ?: continue
                        val cost = s.cost + emission(c) + abs(d - straight) / BETA
                        if (cost < (best?.cost ?: Double.MAX_VALUE)) best = State(c, cost, s, search)
                    }
                    best
                }
            }
            if (next.isEmpty()) {
                // Off the network, or no way to get here from there: start afresh.
                finish(states)
                next = candidates.map { State(it, emission(it), null, null) }
            }
            states = next
            last = f
        }
        finish(states)

        return raw.mapValues { (id, pairs) -> Intervals.of(pairs.toDoubleArray()).tidied(lengths.getValue(id)) }
            .filterValues { !it.isEmpty }
    }

    private fun emission(c: RoadGraph.Candidate) = (c.offset / SIGMA).let { it * it / 2 }
}
