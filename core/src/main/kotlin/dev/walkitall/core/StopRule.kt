package dev.walkitall.core

/**
 * Decides when a recording should stop by itself. Times are in milliseconds, from any steady clock.
 *
 * Phones report walking after a few steps indoors, so a recording that gets nowhere ends soon.
 * One that has set off is given longer, to outlast a wait at a crossing or a chat on the way.
 */
class StopRule(start: Long) {
    private var anchor: Fix? = null
    private var setOff = false
    private var since = start
    private var notBefore = start

    /** Takes a usable GPS reading. */
    @Synchronized fun reading(f: Fix, now: Long) {
        val a = anchor
        if (a != null && distance(a.lat, a.lon, f.lat, f.lon) <= MOVED_METERS) return
        if (a != null) setOff = true
        anchor = f
        since = now
    }

    /**
     * The phone reported walking again: allow time to get going, at the start or after a long stop.
     * It won't report the same walking twice, so stopping now could lose the rest of the walk.
     */
    @Synchronized fun walkingDetected(now: Long) {
        notBefore = now + NOT_SET_OFF_MS
    }

    /** Why to stop now, or null to go on. */
    @Synchronized fun reasonToStop(now: Long): String? {
        if (now < notBefore) return null
        val still = now - since
        return when {
            // Without a reading yet, nothing is known about movement: GPS can be slow to start.
            setOff || anchor == null -> if (still >= STOOD_STILL_MS) "stood still" else null
            else -> if (still >= NOT_SET_OFF_MS) "did not set off" else null
        }
    }

    companion object {
        const val MOVED_METERS = 25.0
        const val NOT_SET_OFF_MS = 2 * 60_000L
        const val STOOD_STILL_MS = 6 * 60_000L
    }
}
