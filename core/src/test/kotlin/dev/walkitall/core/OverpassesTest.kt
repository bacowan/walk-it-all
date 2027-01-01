package dev.walkitall.core

import kotlin.test.Test
import kotlin.test.assertEquals

class OverpassesTest {
    private fun road(id: Long, tags: String, vararg p: Triple<Long, Double, Double>): Overpasses.Road {
        val w = Town.way(id, *p)
        val oneway = if ("oneway=yes" in tags) 1 else 0
        return Overpasses.Road(
            Way(w.id, w.name, w.kind, w.nodes, w.lat, w.lon, oneway), tags.split(" ").associate { it.substringBefore('=') to it.substringAfter('=') },
        )
    }

    private fun n(id: Long, x: Double, y: Double) = Triple(id, x, y)

    /** An eastbound carriageway that splits at x=100 into a flyover and a side road, joining again at x=700. */
    private fun junction(bridge: String = "highway=trunk oneway=yes bridge=yes") = listOf(
        road(1, "highway=trunk oneway=yes", n(1, -400.0, 0.0), n(2, 100.0, 0.0)),
        road(2, "highway=trunk oneway=yes", n(2, 100.0, 0.0), n(3, 120.0, 8.0), n(4, 250.0, 10.0)),
        road(3, bridge, n(4, 250.0, 10.0), n(5, 550.0, 10.0)),
        road(4, "highway=trunk oneway=yes", n(5, 550.0, 10.0), n(6, 680.0, 8.0), n(7, 700.0, 0.0)),
        road(5, "highway=trunk oneway=yes", n(2, 100.0, 0.0), n(8, 120.0, -8.0), n(9, 680.0, -8.0), n(7, 700.0, 0.0)),
        road(6, "highway=trunk oneway=yes", n(7, 700.0, 0.0), n(10, 1200.0, 0.0)),
        // The other carriageway stays at street level, 25 m away.
        road(7, "highway=trunk oneway=yes", n(20, 1200.0, 25.0), n(21, -400.0, 25.0)),
    )

    @Test fun `flyover and its slopes go, the street around them stays`() =
        assertEquals(setOf(2L, 3L, 4L), Overpasses.find(junction()))

    @Test fun `underpass goes too`() =
        assertEquals(setOf(2L, 3L, 4L), Overpasses.find(junction("highway=trunk oneway=yes tunnel=yes")))

    @Test fun `flyover with a pavement stays`() =
        assertEquals(emptySet(), Overpasses.find(junction("highway=trunk oneway=yes bridge=yes sidewalk=left")))

    @Test fun `flyover beside slip roads goes`() {
        val roads = listOf(
            road(1, "highway=trunk oneway=yes bridge=yes", n(1, 0.0, 0.0), n(2, 500.0, 0.0)),
            road(2, "highway=trunk_link oneway=yes", n(3, 0.0, -15.0), n(4, 500.0, -15.0)),
        )
        assertEquals(setOf(1L), Overpasses.find(roads))
    }

    @Test fun `river bridges stay`() {
        val single = listOf(
            road(1, "highway=primary", n(1, 0.0, 0.0), n(2, 300.0, 0.0)),
            road(2, "highway=primary bridge=yes", n(2, 300.0, 0.0), n(3, 700.0, 0.0)),
            road(3, "highway=primary", n(3, 700.0, 0.0), n(4, 900.0, 0.0)),
            road(4, "highway=residential", n(5, 290.0, -300.0), n(2, 300.0, 0.0), n(6, 290.0, 300.0)),
        )
        assertEquals(emptySet(), Overpasses.find(single))
        val short = listOf(
            road(1, "highway=primary", n(1, 0.0, 0.0), n(2, 300.0, 0.0)),
            road(2, "highway=primary bridge=yes", n(2, 300.0, 0.0), n(3, 320.0, 0.0)),
            road(3, "highway=primary", n(3, 320.0, 0.0), n(4, 900.0, 0.0)),
        )
        assertEquals(emptySet(), Overpasses.find(short))
        val double = listOf(
            road(1, "highway=trunk oneway=yes bridge=yes", n(1, 0.0, 0.0), n(2, 400.0, 0.0)),
            road(2, "highway=trunk oneway=yes bridge=yes", n(3, 400.0, 20.0), n(4, 0.0, 20.0)),
        )
        assertEquals(emptySet(), Overpasses.find(double))
    }

    @Test fun `slip roads need a pavement to count`() {
        assertEquals(false, RoadFilter.counts(mapOf("highway" to "trunk_link")))
        assertEquals(true, RoadFilter.counts(mapOf("highway" to "primary_link", "sidewalk" to "right")))
        assertEquals(false, RoadFilter.counts(mapOf("highway" to "trunk", "expressway" to "yes")))
    }
}
