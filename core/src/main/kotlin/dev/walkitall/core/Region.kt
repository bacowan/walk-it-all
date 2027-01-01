package dev.walkitall.core

/**
 * An area made of closed rings under the even-odd rule, so holes and detached parts both work.
 * Rings need not repeat their first point.
 */
class Region(rings: List<List<LatLon>>) {
    val rings: List<List<LatLon>> = rings
        .map { r -> if (r.size > 1 && r.first() == r.last()) r.dropLast(1) else r }
        .filter { it.size >= 3 }

    init { require(this.rings.isNotEmpty()) { "An area needs at least three points" } }

    val bounds = Bounds.of(this.rings.flatten())

    // Each edge is (lat1, lon1, lat2, lon2), and is listed in every latitude band that it spans.
    private val edges: List<DoubleArray> = this.rings.flatMap { r ->
        r.indices.map { i ->
            val a = r[i]
            val b = r[(i + 1) % r.size]
            doubleArrayOf(a.lat, a.lon, b.lat, b.lon)
        }
    }
    private val bandCount = (edges.size / 4).coerceIn(1, 512)
    private val bands = Array(bandCount) { ArrayList<Int>() }.also { bands ->
        edges.forEachIndexed { i, e ->
            for (b in band(minOf(e[0], e[2]))..band(maxOf(e[0], e[2]))) bands[b].add(i)
        }
    }

    private fun band(lat: Double): Int {
        val span = bounds.maxLat - bounds.minLat
        if (span <= 0) return 0
        return ((lat - bounds.minLat) / span * bandCount).toInt().coerceIn(0, bandCount - 1)
    }

    fun contains(lat: Double, lon: Double): Boolean {
        if (!bounds.contains(lat, lon)) return false
        var inside = false
        for (i in bands[band(lat)]) {
            val e = edges[i]
            if ((e[0] > lat) != (e[2] > lat) &&
                lon < (e[3] - e[1]) * (lat - e[0]) / (e[2] - e[0]) + e[1]
            ) inside = !inside
        }
        return inside
    }

    /** The stretches of [way] that lie in this area. */
    fun clip(way: Way): Intervals {
        val out = ArrayList<Double>()
        for (i in 0 until way.size - 1) {
            val cuts = crossings(way.lat[i], way.lon[i], way.lat[i + 1], way.lon[i + 1])
            var from = 0.0
            for (to in cuts + 1.0) {
                if (to > from) {
                    val mid = (from + to) / 2
                    val lat = way.lat[i] + mid * (way.lat[i + 1] - way.lat[i])
                    val lon = way.lon[i] + mid * (way.lon[i + 1] - way.lon[i])
                    if (contains(lat, lon)) {
                        val len = way.along[i + 1] - way.along[i]
                        out += way.along[i] + from * len
                        out += way.along[i] + to * len
                    }
                }
                from = to
            }
        }
        return Intervals.of(out.toDoubleArray())
    }

    /** Sorted fractions along the segment at which it crosses the outline. */
    private fun crossings(lat1: Double, lon1: Double, lat2: Double, lon2: Double): List<Double> {
        val lo = minOf(lat1, lat2)
        val hi = maxOf(lat1, lat2)
        if (hi < bounds.minLat || lo > bounds.maxLat) return emptyList()
        val out = ArrayList<Double>(2)
        val dLat = lat2 - lat1
        val dLon = lon2 - lon1
        for (b in band(lo)..band(hi)) for (i in bands[b]) {
            val e = edges[i]
            val eLat = e[2] - e[0]
            val eLon = e[3] - e[1]
            val det = dLat * eLon - dLon * eLat
            if (det == 0.0) continue
            val t = ((e[0] - lat1) * eLon - (e[1] - lon1) * eLat) / det
            val u = ((e[0] - lat1) * dLon - (e[1] - lon1) * dLat) / det
            if (t > 0 && t < 1 && u in 0.0..1.0) out += t
        }
        out.sort()
        return out
    }

    fun touches(cell: Cell): Boolean {
        val b = cell.bounds
        if (b.maxLat < bounds.minLat || b.minLat > bounds.maxLat ||
            b.maxLon < bounds.minLon || b.minLon > bounds.maxLon
        ) return false
        if (contains(b.minLat, b.minLon)) return true
        if (rings.any { r -> b.contains(r[0].lat, r[0].lon) }) return true
        return crossings(b.minLat, b.minLon, b.minLat, b.maxLon).isNotEmpty() ||
            crossings(b.maxLat, b.minLon, b.maxLat, b.maxLon).isNotEmpty() ||
            crossings(b.minLat, b.minLon, b.maxLat, b.minLon).isNotEmpty() ||
            crossings(b.minLat, b.maxLon, b.maxLat, b.maxLon).isNotEmpty()
    }

    fun cells(): List<Cell> = Cell.covering(bounds).filter(::touches)
}

data class AreaStats(val totalMeters: Double, val walkedMeters: Double) {
    val fraction: Double get() = if (totalMeters <= 0) 0.0 else walkedMeters / totalMeters
}

/** Adds up road lengths in [region]. Feed it each way once. */
class AreaCounter(private val region: Region) {
    private var total = 0.0
    private var walked = 0.0

    /** [divided] is where the road's other side is a way of its own: each then counts for half. */
    fun add(way: Way, covered: Intervals?, divided: Intervals = Intervals.EMPTY) {
        val inside = region.clip(way)
        fun length(i: Intervals) = i.length - (i intersect divided).length / 2
        total += length(inside)
        if (covered != null) walked += length(inside intersect covered)
    }

    fun stats() = AreaStats(total, walked)
}
