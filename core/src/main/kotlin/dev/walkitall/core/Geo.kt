package dev.walkitall.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

const val METERS_PER_DEGREE = 6_371_008.8 * PI / 180.0

data class LatLon(val lat: Double, val lon: Double)

data class Bounds(val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double) {
    fun contains(lat: Double, lon: Double) = lat in minLat..maxLat && lon in minLon..maxLon

    fun padded(meters: Double): Bounds {
        val dLat = meters / METERS_PER_DEGREE
        val dLon = meters / (METERS_PER_DEGREE * cos(Math.toRadians((minLat + maxLat) / 2)))
        return Bounds(minLat - dLat, minLon - dLon, maxLat + dLat, maxLon + dLon)
    }

    companion object {
        fun of(points: Iterable<LatLon>): Bounds {
            var a = Double.MAX_VALUE; var b = Double.MAX_VALUE
            var c = -Double.MAX_VALUE; var d = -Double.MAX_VALUE
            for (p in points) {
                a = minOf(a, p.lat); b = minOf(b, p.lon); c = maxOf(c, p.lat); d = maxOf(d, p.lon)
            }
            return Bounds(a, b, c, d)
        }
    }
}

/** Equirectangular distance; error is negligible at the scale of streets. */
fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val k = cos(Math.toRadians((lat1 + lat2) / 2))
    return hypot((lat2 - lat1), (lon2 - lon1) * k) * METERS_PER_DEGREE
}

/** An OSM way. [nodes], [lat] and [lon] have the same size; positions along it are metres from the start. */
class Way(
    val id: Long,
    val name: String?,
    val kind: String,
    val nodes: LongArray,
    val lat: DoubleArray,
    val lon: DoubleArray,
    /** 1 or -1 for traffic along or against the way's direction, and 0 for both. */
    val oneway: Int = 0,
    /** The road's number. */
    val ref: String? = null,
) {
    val size get() = nodes.size

    val along: DoubleArray = DoubleArray(nodes.size).also {
        for (i in 1 until it.size) it[i] = it[i - 1] + distance(lat[i - 1], lon[i - 1], lat[i], lon[i])
    }
    val length: Double get() = along.last()

    fun pointAt(m: Double): LatLon {
        val i = segmentAt(m)
        val len = along[i + 1] - along[i]
        val t = if (len == 0.0) 0.0 else ((m - along[i]) / len).coerceIn(0.0, 1.0)
        return LatLon(lat[i] + t * (lat[i + 1] - lat[i]), lon[i] + t * (lon[i + 1] - lon[i]))
    }

    /** The geometry between two positions along the way. */
    fun slice(from: Double, to: Double): List<LatLon> = buildList {
        add(pointAt(from))
        for (i in 0 until this@Way.size) if (along[i] > from && along[i] < to) add(LatLon(lat[i], lon[i]))
        add(pointAt(to))
    }

    internal fun segmentAt(m: Double): Int {
        val i = along.binarySearch(m).let { if (it >= 0) it else -it - 2 }
        return i.coerceIn(0, size - 2)
    }
}
