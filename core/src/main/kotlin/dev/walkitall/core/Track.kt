package dev.walkitall.core

/** One GPS reading. */
data class Fix(val time: Long, val lat: Double, val lon: Double, val accuracy: Float)

/** Turns raw readings into stretches that were plausibly walked. */
object TrackFilter {
    const val MAX_ACCURACY = 35f
    private const val MIN_STEP_METERS = 8.0
    private const val MAX_GAP_MS = 120_000L

    /** 15 km/h: a brisk run passes, a vehicle or bicycle in flowing traffic does not. */
    private const val MAX_SPEED = 4.2

    /** Speed is judged over at least this long, since a single step is mostly GPS noise. */
    private const val SPEED_WINDOW_MS = 20_000L

    fun clean(raw: List<Fix>): List<List<Fix>> {
        val good = raw.filter { it.accuracy <= MAX_ACCURACY }.sortedBy { it.time }
        val slow = BooleanArray(good.size) { true }
        var j = 0
        for (i in good.indices) {
            while (j < i && good[i].time - good[j + 1].time >= SPEED_WINDOW_MS) j++
            val dt = good[i].time - good[j].time
            if (dt < SPEED_WINDOW_MS || dt > MAX_GAP_MS) continue
            val d = distance(good[j].lat, good[j].lon, good[i].lat, good[i].lon)
            if (d / (dt / 1000.0) > MAX_SPEED) for (k in j..i) slow[k] = false
        }

        val out = ArrayList<List<Fix>>()
        var current = ArrayList<Fix>()
        var lastTime = 0L
        fun flush() {
            if (current.size >= 2) out += current
            current = ArrayList()
        }
        for (i in good.indices) {
            val f = good[i]
            if (!slow[i]) { flush(); continue }
            // lastTime also counts readings skipped for being too close, so standing still is no gap.
            if (current.isNotEmpty() && f.time - lastTime > MAX_GAP_MS) flush()
            lastTime = f.time
            val p = current.lastOrNull()
            if (p == null || distance(p.lat, p.lon, f.lat, f.lon) >= MIN_STEP_METERS) current += f
        }
        flush()
        return out
    }

    fun length(track: List<Fix>): Double =
        track.zipWithNext { a, b -> distance(a.lat, a.lon, b.lat, b.lon) }.sum()
}
