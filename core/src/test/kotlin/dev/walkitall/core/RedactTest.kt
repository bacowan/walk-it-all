package dev.walkitall.core

import kotlin.test.Test
import kotlin.test.assertEquals

class RedactTest {
    @Test fun `positions are removed`() {
        assertEquals("Failed https://tiles.example.org/…", Redact("Failed https://tiles.example.org/planet/14/14552/6453.pbf?k=1"))
        assertEquals("tile #/#/# missing", Redact("tile 14/14552/6453 missing"))
        assertEquals("""near {"lat":#,"lon":#}""", Redact("""near {"lat":51.5012345,"lon":-0.1419}"""))
    }

    @Test fun `measurements are kept`() {
        val line = "10-31 12:01:02.123 match ms=1532 km=4.21 version=1.0.7 share=97.5"
        assertEquals(line, Redact(line))
    }
}
