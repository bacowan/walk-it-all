package dev.walkitall.core

import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DividedRoadsTest {
    private fun at(x: Double, y: Double) = LatLon(51.5 + y / METERS_PER_DEGREE, x / (METERS_PER_DEGREE * cos(Math.toRadians(51.5))))

    private fun way(id: Long, name: String?, vararg p: LatLon, kind: String = "primary", oneway: Int = 1, ref: String? = null) = Way(
        id, name, kind, LongArray(p.size) { id * 1000 + it }, DoubleArray(p.size) { p[it].lat }, DoubleArray(p.size) { p[it].lon }, oneway, ref,
    )

    private fun east(id: Long, name: String?, y: Double = 0.0, kind: String = "primary", oneway: Int = 1, ref: String? = null) =
        way(id, name, at(0.0, y), at(1000.0, y), kind = kind, oneway = oneway, ref = ref)

    private fun west(id: Long, name: String?, y: Double = 20.0, kind: String = "primary", oneway: Int = 1, ref: String? = null) =
        way(id, name, at(1000.0, y), at(0.0, y), kind = kind, oneway = oneway, ref = ref)

    private fun paired(a: Way, b: Way) = DividedRoads(listOf(a, b)).run { divided(a).length > 0 && divided(b).length > 0 }

    @Test fun `walking part of one side covers the same part of the other`() {
        val roads = DividedRoads(listOf(east(1, "High Road"), west(2, "High Road")))
        val other = roads.otherSides(mapOf(1L to Intervals.of(doubleArrayOf(100.0, 400.0))))
        assertEquals(setOf(2L), other.keys)
        assertEquals(listOf(600.0, 900.0), other.getValue(2).flat.toList().map { Math.round(it / 5) * 5.0 })
    }

    @Test fun `length counts once`() {
        val ways = listOf(east(1, "High Road"), west(2, "High Road"), way(3, "Side Street", at(500.0, 30.0), at(500.0, 230.0), oneway = 0))
        val roads = DividedRoads(ways)
        val walked = mapOf(1L to Intervals.of(doubleArrayOf(0.0, 500.0)))
        val counter = AreaCounter(Region(listOf(listOf(at(-50.0, -50.0), at(1050.0, -50.0), at(1050.0, 300.0), at(-50.0, 300.0)))))
        for (w in ways) counter.add(w, listOfNotNull(walked[w.id], roads.otherSides(walked)[w.id]).reduceOrNull(Intervals::plus), roads.divided(w))
        assertEquals(1200.0, counter.stats().totalMeters, 2.0)
        assertEquals(500.0, counter.stats().walkedMeters, 5.0)
    }

    @Test fun `only the divided part is shared`() {
        val long = way(1, "High Road", at(-500.0, 0.0), at(1000.0, 0.0))
        val roads = DividedRoads(listOf(long, west(2, "High Road")))
        assertEquals(1000.0, roads.divided(long).length, 20.0)
        assertEquals(1000.0, roads.divided(west(2, "High Road")).length, 1.0)
    }

    @Test fun `bends and split ways are followed`() {
        fun arc(id: Long, r: Double, from: Int, to: Int) =
            way(id, "Ring", *(if (from < to) (from..to step 10) else (from downTo to step 10)).map { at(r * cos(Math.toRadians(it.toDouble())), r * sin(Math.toRadians(it.toDouble()))) }.toTypedArray())
        val inner = arc(1, 200.0, 0, 90)
        val outer = listOf(arc(2, 225.0, 90, 40), arc(3, 225.0, 40, 0))
        val other = DividedRoads(outer + inner).otherSides(mapOf(1L to Intervals.of(doubleArrayOf(0.0, inner.length))))
        for (o in outer) assertEquals(o.length, other.getValue(o.id).length, 0.1)
    }

    @Test fun `different streets are not paired`() {
        assertTrue(!paired(east(1, "First Street"), west(2, "Second Street")), "names differ")
        assertTrue(!paired(east(1, null, kind = "residential"), west(2, null, kind = "residential")), "nameless back streets")
        assertTrue(!paired(east(1, "High Road"), east(2, "High Road", 20.0)), "same direction")
        assertTrue(!paired(east(1, "High Road"), west(2, "High Road", 100.0)), "too far apart")
        assertTrue(!paired(east(1, null), west(2, null, 60.0)), "too far apart to tell without a name")
        assertTrue(!paired(east(1, "High Road"), west(2, "High Road", oneway = 0)), "two-way")
        assertTrue(!paired(east(1, null, ref = "A1"), west(2, null, ref = "A2")), "numbers differ")
        assertTrue(!paired(east(1, "High Road"), way(2, "High Road", at(2000.0, 20.0), at(1010.0, 20.0))), "further along")
    }

    @Test fun `numbers and main roads are enough without a name`() {
        assertTrue(paired(east(1, null, ref = "357"), west(2, null, ref = "357")))
        assertTrue(paired(east(1, null, ref = "357"), west(2, null, 80.0, ref = "357")), "with a motorway in between")
        assertTrue(paired(east(1, null, kind = "trunk"), west(2, null, kind = "trunk")))
        assertTrue(paired(east(1, "High Road"), east(2, "High Road", 20.0, oneway = -1)), "drawn against the traffic")
    }

    @Test fun `direction and number are read, except at roundabouts`() {
        fun parse(tags: String) = Overpass.parseRoads(
            """{"elements":[{"type":"way","id":1,"nodes":[1,2],"geometry":[{"lat":51.5,"lon":0.0},{"lat":51.501,"lon":0.0}],"tags":{"highway":"primary",$tags}}]}"""
                .byteInputStream(),
        ).single()
        assertEquals(1 to "A1", parse(""""oneway":"yes","ref":"A1"""").let { it.oneway to it.ref })
        assertEquals(-1, parse(""""oneway":"-1"""").oneway)
        assertEquals(0, parse(""""oneway":"no"""").oneway)
        assertEquals(0, parse(""""oneway":"yes","junction":"roundabout"""").oneway)
    }
}
