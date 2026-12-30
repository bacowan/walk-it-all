package dev.walkitall.core

import java.util.Random
import kotlin.math.cos

/** A flat test town: coordinates are metres east and north of a point in the city. */
object Town {
    private const val LAT = 51.5
    private const val LON = -0.1
    fun at(x: Double, y: Double) = LatLon(
        LAT + y / METERS_PER_DEGREE,
        LON + x / (METERS_PER_DEGREE * cos(Math.toRadians(LAT))),
    )

    fun way(id: Long, vararg pts: Triple<Long, Double, Double>): Way {
        val p = pts.map { at(it.second, it.third) }
        return Way(id, "Way $id", "residential", LongArray(pts.size) { pts[it].first },
            p.map { it.lat }.toDoubleArray(), p.map { it.lon }.toDoubleArray())
    }

    /** Streets every 100 m: ways 0..n run east at y=100*id, ways 100..100+n run north. */
    fun grid(n: Int = 5): List<Way> {
        fun node(i: Int, j: Int) = Triple(1000L + i * 100 + j, i * 100.0, j * 100.0)
        return (0..n).map { j -> way(j.toLong(), *Array(n + 1) { i -> node(i, j) }) } +
            (0..n).map { i -> way(100L + i, *Array(n + 1) { j -> node(i, j) }) }
    }

    /** Walks along the corners at 1.4 m/s with a reading every 5 s. */
    fun walk(corners: List<Pair<Double, Double>>, noise: Double, seed: Long = 1, speed: Double = 1.4): List<Fix> {
        val r = Random(seed)
        val out = ArrayList<Fix>()
        var t = 1_700_000_000_000L
        for ((a, b) in corners.zipWithNext()) {
            val len = Math.hypot(b.first - a.first, b.second - a.second)
            var d = 0.0
            while (d < len) {
                val f = d / len
                val p = at(
                    a.first + f * (b.first - a.first) + r.nextGaussian() * noise,
                    a.second + f * (b.second - a.second) + r.nextGaussian() * noise,
                )
                out += Fix(t, p.lat, p.lon, 10f)
                t += 5000
                d += speed * 5
            }
        }
        val p = at(corners.last().first, corners.last().second)
        out += Fix(t, p.lat, p.lon, 10f)
        return out
    }

    fun box(x1: Double, y1: Double, x2: Double, y2: Double) = listOf(at(x1, y1), at(x2, y1), at(x2, y2), at(x1, y2))
}
