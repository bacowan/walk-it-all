package dev.walkitall.core

/**
 * A sorted, non-overlapping set of stretches along a way, stored flat as
 * `[start0, end0, start1, end1, ...]` in metres.
 */
class Intervals private constructor(val flat: DoubleArray) {
    val isEmpty get() = flat.isEmpty()
    val length: Double get() = (flat.indices step 2).sumOf { flat[it + 1] - flat[it] }

    inline fun forEach(block: (Double, Double) -> Unit) {
        for (i in flat.indices step 2) block(flat[i], flat[i + 1])
    }

    operator fun contains(m: Double): Boolean {
        forEach { s, e -> if (m in s..e) return true }
        return false
    }

    operator fun plus(other: Intervals): Intervals = when {
        isEmpty -> other
        other.isEmpty -> this
        else -> of(flat + other.flat)
    }

    infix fun intersect(other: Intervals): Intervals {
        val out = ArrayList<Double>()
        var i = 0
        var j = 0
        while (i < flat.size && j < other.flat.size) {
            val s = maxOf(flat[i], other.flat[j])
            val e = minOf(flat[i + 1], other.flat[j + 1])
            if (e > s) { out += s; out += e }
            if (flat[i + 1] < other.flat[j + 1]) i += 2 else j += 2
        }
        return Intervals(out.toDoubleArray())
    }

    /**
     * Removes GPS artefacts: specks left by merely crossing a street, small gaps, and the last few
     * metres before the end of a street that sampling did not quite reach.
     */
    fun tidied(wayLength: Double): Intervals {
        val closed = of(flat, gap = SNAP_METERS)
        val out = ArrayList<Double>()
        closed.forEach { s, e ->
            if (e - s >= minOf(MIN_STRETCH_METERS, wayLength * 0.6)) {
                out += if (s <= SNAP_METERS) 0.0 else s
                out += if (e >= wayLength - SNAP_METERS) wayLength else e
            }
        }
        return Intervals(out.toDoubleArray())
    }

    companion object {
        const val SNAP_METERS = 12.0
        const val MIN_STRETCH_METERS = 15.0
        val EMPTY = Intervals(DoubleArray(0))

        /** Builds a set from unordered, possibly overlapping pairs, merging those at most [gap] apart. */
        fun of(pairs: DoubleArray, gap: Double = 0.01): Intervals {
            require(pairs.size % 2 == 0)
            val order = (0 until pairs.size / 2).sortedBy { minOf(pairs[2 * it], pairs[2 * it + 1]) }
            val out = ArrayList<Double>()
            for (k in order) {
                val s = minOf(pairs[2 * k], pairs[2 * k + 1])
                val e = maxOf(pairs[2 * k], pairs[2 * k + 1])
                if (out.isNotEmpty() && s <= out.last() + gap) out[out.lastIndex] = maxOf(out.last(), e)
                else { out += s; out += e }
            }
            return Intervals(out.toDoubleArray())
        }
    }
}
