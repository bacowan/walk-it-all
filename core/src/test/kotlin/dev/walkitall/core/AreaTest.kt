package dev.walkitall.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AreaTest {
    private fun stats(region: Region, covered: Map<Long, Intervals> = emptyMap()) =
        AreaCounter(region).also { c -> Town.grid().forEach { c.add(it, covered[it.id]) } }.stats()

    @Test fun `roads are cut at the outline`() {
        // 50..250 holds two streets each way, 200 m of each.
        val r = Region(listOf(Town.box(50.0, 50.0, 250.0, 250.0)))
        val walked = mapOf(1L to Intervals.of(doubleArrayOf(0.0, 150.0)), 5L to Intervals.of(doubleArrayOf(0.0, 500.0)))
        val s = stats(r, walked)
        assertEquals(800.0, s.totalMeters, 0.5)
        assertEquals(100.0, s.walkedMeters, 0.5)
        assertEquals(0.125, s.fraction, 0.001)
    }

    @Test fun `holes are left out`() {
        val r = Region(listOf(Town.box(-50.0, -50.0, 550.0, 550.0), Town.box(150.0, 150.0, 250.0, 250.0)))
        assertEquals(6000.0 - 200.0, stats(r).totalMeters, 0.5)
    }

    @Test fun `concave outline with many points`() {
        val ring = (0 until 2000).map {
            val a = it * 2 * Math.PI / 2000
            Town.at(250 + 200 * Math.cos(a), 250 + 200 * Math.sin(a))
        }
        // Chords of a circle of radius 200 at 50 and 150 m from the centre, four of each.
        val expected = 4 * 2 * (Math.sqrt(40000.0 - 2500) + Math.sqrt(40000.0 - 22500))
        assertEquals(expected, stats(Region(listOf(ring))).totalMeters, 1.0)
    }

    @Test fun `empty area is zero percent`() = assertEquals(0.0, AreaStats(0.0, 0.0).fraction)

    @Test fun `cells cover the area and round trip`() {
        val r = Region(listOf(Town.box(0.0, 0.0, 6000.0, 6000.0)))
        val cells = r.cells().toSet()
        for (x in 1..59) for (y in 1..59) Town.at(x * 100.0, y * 100.0).let { assertTrue(Cell.at(it.lat, it.lon) in cells) }
        for (c in cells) assertEquals(c, Cell.fromKey(c.key))
        val tiny = Region(listOf(Town.box(10.0, 10.0, 20.0, 20.0)))
        assertEquals(listOf(Town.at(15.0, 15.0).let { Cell.at(it.lat, it.lon) }), tiny.cells())
    }

    @Test fun `interval arithmetic`() {
        val a = Intervals.of(doubleArrayOf(30.0, 20.0, 0.0, 10.0, 5.0, 15.0))
        assertEquals(listOf(0.0, 15.0, 20.0, 30.0), a.flat.toList())
        assertEquals(listOf(10.0, 15.0, 20.0, 25.0), (a intersect Intervals.of(doubleArrayOf(10.0, 25.0))).flat.toList())
        assertEquals(listOf(0.0, 100.0), Intervals.of(doubleArrayOf(5.0, 50.0, 55.0, 92.0)).tidied(100.0).flat.toList())
        assertTrue(Intervals.of(doubleArrayOf(40.0, 45.0)).tidied(100.0).isEmpty)
    }

    @Test fun `road filter`() {
        fun f(vararg t: Pair<String, String>) = RoadFilter.counts(mapOf(*t))
        assertTrue(f("highway" to "residential"))
        assertTrue(f("highway" to "footway"))
        assertTrue(f("highway" to "service", "service" to "alley"))
        assertTrue(f("highway" to "residential", "access" to "private", "foot" to "yes"))
        assertFalse(f("highway" to "motorway"))
        assertFalse(f("highway" to "trunk", "motorroad" to "yes"))
        assertFalse(f("highway" to "footway", "footway" to "sidewalk"))
        assertFalse(f("highway" to "service", "service" to "driveway"))
        assertFalse(f("highway" to "residential", "access" to "private"))
        assertFalse(f("highway" to "cycleway"))
    }
}
