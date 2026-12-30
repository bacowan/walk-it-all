package dev.walkitall.core

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** A zoom-14 web-mercator tile: the unit in which road data is downloaded and looked up. */
data class Cell(val x: Int, val y: Int) {
    val key: Long get() = x.toLong() * N + y

    val bounds: Bounds get() = Bounds(latOf(y + 1), lonOf(x), latOf(y), lonOf(x + 1))

    companion object {
        private const val N = 1 shl 14

        fun fromKey(key: Long) = Cell((key / N).toInt(), (key % N).toInt())

        fun at(lat: Double, lon: Double): Cell {
            val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            val x = floor((lon + 180) / 360 * N).toInt()
            val y = floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * N).toInt()
            return Cell(x.coerceIn(0, N - 1), y.coerceIn(0, N - 1))
        }

        fun covering(b: Bounds): List<Cell> {
            val a = at(b.maxLat, b.minLon)
            val z = at(b.minLat, b.maxLon)
            return (a.x..z.x).flatMap { x -> (a.y..z.y).map { y -> Cell(x, y) } }
        }

        /** How many cells [covering] would return, without building them. */
        fun countCovering(b: Bounds): Long {
            val a = at(b.maxLat, b.minLon)
            val z = at(b.minLat, b.maxLon)
            return (z.x - a.x + 1L) * (z.y - a.y + 1L)
        }

        /** Every cell a way may touch. */
        fun touching(way: Way): Set<Cell> {
            val out = HashSet<Cell>()
            for (i in 0 until way.size - 1) {
                out += covering(
                    Bounds(
                        minOf(way.lat[i], way.lat[i + 1]), minOf(way.lon[i], way.lon[i + 1]),
                        maxOf(way.lat[i], way.lat[i + 1]), maxOf(way.lon[i], way.lon[i + 1]),
                    ),
                )
            }
            return out
        }

        private fun lonOf(x: Int) = x.toDouble() / N * 360 - 180
        private fun latOf(y: Int) = Math.toDegrees(atan(sinh(PI * (1 - 2.0 * y / N))))
    }
}
