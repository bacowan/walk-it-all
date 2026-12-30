package dev.walkitall.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MatchingTest {
    private fun match(fixes: List<Fix>, ways: List<Way> = Town.grid()): Map<Long, Intervals> {
        val graph = RoadGraph(ways)
        val out = HashMap<Long, Intervals>()
        for (t in TrackFilter.clean(fixes)) for ((id, iv) in MapMatcher.match(t, graph)) out.merge(id, iv, Intervals::plus)
        return out
    }

    @Test fun `half a street gives half its length`() {
        val m = match(Town.walk(listOf(0.0 to 200.0, 250.0 to 200.0), noise = 0.0))
        assertEquals(setOf(2L), m.keys)
        assertEquals(250.0, m.getValue(2).length, 13.0)
    }

    @Test fun `noisy walk round corners covers what was walked`() {
        val route = listOf(0.0 to 0.0, 300.0 to 0.0, 300.0 to 200.0, 100.0 to 200.0)
        for (seed in 1L..30L) {
            val m = match(Town.walk(route, noise = 5.0, seed = seed))
            val right = listOf(0L to (0.0 to 300.0), 103L to (0.0 to 200.0), 2L to (100.0 to 300.0))
            val hit = right.sumOf { (id, r) ->
                ((m[id] ?: Intervals.EMPTY) intersect Intervals.of(doubleArrayOf(r.first, r.second))).length
            }
            val all = m.values.sumOf { it.length }
            assertTrue(hit > 670, "seed $seed: only $hit of 700 m found")
            assertTrue(all - hit < 45, "seed $seed: ${all - hit} m wrongly coloured in")
        }
    }

    @Test fun `crossing streets does not colour them in`() {
        val m = match(Town.walk(listOf(0.0 to 0.0, 500.0 to 0.0), noise = 0.0))
        assertEquals(setOf(0L), m.keys)
        assertEquals(500.0, m.getValue(0).length, 1.0)
    }

    @Test fun `parallel lane 30 m away is not picked up`() {
        val main = Town.way(1, Triple(1, 0.0, 0.0), Triple(2, 600.0, 0.0))
        val lane = Town.way(2, Triple(3, 0.0, 30.0), Triple(4, 600.0, 30.0))
        val m = match(Town.walk(listOf(0.0 to 0.0, 600.0 to 0.0), noise = 6.0), listOf(main, lane))
        assertEquals(setOf(1L), m.keys)
    }

    @Test fun `open ground covers nothing`() {
        assertTrue(match(Town.walk(listOf(1000.0 to 1000.0, 1500.0 to 1400.0), noise = 3.0)).isEmpty())
    }

    @Test fun `loop road is walked right round`() {
        val stem = Town.way(1, Triple(1, -100.0, 0.0), Triple(2, 0.0, 0.0))
        val loop = Town.way(2, Triple(2, 0.0, 0.0), Triple(3, 100.0, 0.0), Triple(4, 100.0, 100.0), Triple(5, 0.0, 100.0), Triple(2, 0.0, 0.0))
        val route = listOf(-100.0 to 0.0, 100.0 to 0.0, 100.0 to 100.0, 0.0 to 100.0, 0.0 to 0.0, -100.0 to 0.0)
        val m = match(Town.walk(route, noise = 2.0), listOf(stem, loop))
        assertEquals(400.0, m.getValue(2).length, 5.0)
    }

    @Test fun `vehicle speed is rejected`() {
        assertTrue(TrackFilter.clean(Town.walk(listOf(0.0 to 0.0, 3000.0 to 0.0), 3.0, speed = 9.0)).isEmpty())
    }

    @Test fun `walk after a bus ride is kept`() {
        val bus = Town.walk(listOf(0.0 to 0.0, 2000.0 to 0.0), 0.0, speed = 9.0)
        val walk = Town.walk(listOf(2000.0 to 0.0, 2300.0 to 0.0), 0.0).map { it.copy(time = it.time + 300_000) }
        val kept = TrackFilter.clean(bus + walk)
        assertEquals(1, kept.size)
        assertEquals(300.0, TrackFilter.length(kept[0]), 30.0)
    }

    @Test fun `long pause does not split a walk`() {
        val a = Town.walk(listOf(0.0 to 0.0, 200.0 to 0.0), 0.0)
        val t = a.last().time
        val pause = (1..60).map { a.last().copy(time = t + it * 5000) }
        val b = Town.walk(listOf(200.0 to 0.0, 400.0 to 0.0), 0.0).map { it.copy(time = it.time - 1_700_000_000_000L + t + 305_000) }
        assertEquals(1, TrackFilter.clean(a + pause + b).size)
    }
}
