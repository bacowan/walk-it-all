package dev.walkitall.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DataTest {
    private fun String.stream() = ByteArrayInputStream(toByteArray())

    @Test fun `reads roads and skips pavements`() {
        val ways = Overpass.parseRoads("""{"version":0.6,"elements":[
          {"type":"way","id":1,"bounds":{"minlat":1,"minlon":1,"maxlat":1,"maxlon":1},"nodes":[1,2],
           "geometry":[{"lat":51.5,"lon":-0.1},{"lat":51.501,"lon":-0.1}],"tags":{"highway":"residential","name":"A St"}},
          {"type":"way","id":2,"nodes":[1,2],"geometry":[{"lat":51.5,"lon":-0.1},{"lat":51.501,"lon":-0.1}],
           "tags":{"highway":"footway","footway":"sidewalk"}}]}""".stream())
        assertEquals(listOf(1L), ways.map { it.id })
        assertEquals("A St", ways[0].name)
        assertEquals(111.2, ways[0].length, 0.1)
    }

    @Test fun `server timeout is an error and not an empty map`() {
        assertFailsWith<Overpass.ServerException> {
            Overpass.parseRoads("""{"elements":[],"remark":"runtime error: Query timed out"}""".stream())
        }
    }

    @Test fun `joins a boundary from pieces in any direction`() {
        val r = Overpass.parseOutline("""{"elements":[{"type":"relation","id":9,"members":[
          {"type":"way","ref":1,"role":"outer","geometry":[{"lat":0,"lon":0},{"lat":0,"lon":1}]},
          {"type":"way","ref":2,"role":"outer","geometry":[{"lat":1,"lon":1},{"lat":0,"lon":1}]},
          {"type":"node","ref":4,"role":"label","lat":1,"lon":1},
          {"type":"way","ref":3,"role":"outer","geometry":[{"lat":1,"lon":1},{"lat":1,"lon":0},{"lat":0,"lon":0}]}]}]}""".stream())!!
        assertEquals(4, r.rings.single().size)
        assertTrue(r.contains(0.5, 0.5))
        assertFalse(r.contains(1.5, 0.5))
    }

    @Test fun `queries use dots whatever the locale`() {
        val old = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertTrue("(1.5000000,2.5000000,3.5000000,4.5000000)" in Overpass.roadsQuery(Bounds(1.5, 2.5, 3.5, 4.5)))
        } finally { java.util.Locale.setDefault(old) }
    }

    private fun walk(id: String, start: Long) =
        Backup.WalkRecord(id, start, start + 1, PackedFixes.pack(Town.walk(listOf(0.0 to 0.0, 100.0 to 0.0), 3.0)))

    @Test fun `backup round trips`() {
        val b = Backup(walks = listOf(walk("a", 1)), deleted = setOf("z"))
        val out = ByteArrayOutputStream().also { b.write(it) }.toByteArray()
        assertEquals(b, Backup.read(ByteArrayInputStream(out)))
        val before = Town.walk(listOf(0.0 to 0.0, 100.0 to 0.0), 3.0)
        val after = b.walks[0].fixes.unpack()
        assertEquals(before.map { it.time }, after.map { it.time })
        for ((x, y) in before.zip(after)) assertTrue(distance(x.lat, x.lon, y.lat, y.lon) < 0.2)
    }

    @Test fun `new phone keeps the old backup and deletions stay deleted`() {
        val cloud = Backup(walks = listOf(walk("a", 1), walk("b", 2)))
        assertEquals(listOf("a", "b"), Backup().merge(cloud).walks.map { it.id })
        val phone = Backup(walks = listOf(walk("c", 3)), deleted = setOf("a"))
        assertEquals(listOf("b", "c"), phone.merge(cloud).walks.map { it.id })
        assertEquals(phone.merge(cloud), cloud.merge(phone))
    }

    @Test fun `newer backup is refused`() {
        val out = ByteArrayOutputStream().also { Backup(version = 99).write(it) }.toByteArray()
        assertFailsWith<IllegalStateException> { Backup.read(ByteArrayInputStream(out)) }
    }
}
