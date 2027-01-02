package dev.walkitall.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StopRuleTest {
    private val minute = 60_000L
    private fun at(meters: Double) = Fix(0, 51.5 + meters / 111_195, 0.0, 10f)

    @Test fun `a few steps indoors end after two minutes`() {
        val rule = StopRule(0)
        for (s in 5L..115L step 5) rule.reading(at(if (s % 10 == 0L) 12.0 else 0.0), s * 1000)
        assertNull(rule.reasonToStop(2 * minute))
        assertEquals("did not set off", rule.reasonToStop(2 * minute + 5_000))
    }

    @Test fun `a wait during a walk is outlasted`() {
        val rule = StopRule(0)
        rule.reading(at(0.0), 0)
        rule.reading(at(30.0), minute)
        rule.reading(at(35.0), 4 * minute)
        assertNull(rule.reasonToStop(7 * minute - 1))
        assertEquals("stood still", rule.reasonToStop(7 * minute))
    }

    @Test fun `a slow walk keeps going`() {
        val rule = StopRule(0)
        for (s in 0L..1800L step 5) {
            rule.reading(at(s * 0.4), s * 1000)
            assertNull(rule.reasonToStop(s * 1000), "at $s s")
        }
    }

    @Test fun `no GPS yet is not taken for standing still`() {
        val rule = StopRule(0)
        assertNull(rule.reasonToStop(5 * minute))
        rule.reading(at(0.0), 5 * minute)
        assertNull(rule.reasonToStop(6 * minute))
        assertEquals("did not set off", rule.reasonToStop(7 * minute))
    }

    @Test fun `no GPS at all ends too`() = assertEquals("stood still", StopRule(0).reasonToStop(6 * minute))

    @Test fun `setting off again after a long stop is not cut short`() {
        val rule = StopRule(0)
        rule.reading(at(0.0), 0)
        rule.reading(at(30.0), minute)
        rule.walkingDetected(7 * minute - 10_000)
        assertNull(rule.reasonToStop(7 * minute))
        rule.reading(at(60.0), 8 * minute)
        assertNull(rule.reasonToStop(14 * minute - 1))
        assertEquals("stood still", rule.reasonToStop(14 * minute))
    }

    @Test fun `a few steps during a long stop only delay the end`() {
        val rule = StopRule(0)
        rule.reading(at(0.0), 0)
        rule.reading(at(30.0), minute)
        rule.walkingDetected(2 * minute)
        assertEquals("stood still", rule.reasonToStop(7 * minute))
        rule.walkingDetected(7 * minute)
        assertNull(rule.reasonToStop(9 * minute - 1))
        assertEquals("stood still", rule.reasonToStop(9 * minute))
    }

    @Test fun `walking detected again gives a slow start more time`() {
        val rule = StopRule(0)
        rule.reading(at(0.0), 0)
        rule.walkingDetected(minute)
        assertNull(rule.reasonToStop(3 * minute - 1))
        assertEquals("did not set off", rule.reasonToStop(3 * minute))
    }
}
