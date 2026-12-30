package dev.walkitall.core

import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToInt
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/**
 * Everything that cannot be recreated: recorded walks and chosen areas. Road data and the coloured-in
 * stretches are left out, since both are rebuilt from OpenStreetMap and the walks.
 */
@Serializable
data class Backup(
    val version: Int = VERSION,
    val walks: List<WalkRecord> = emptyList(),
    val areas: List<AreaRecord> = emptyList(),
    /** Ids of deleted walks and areas, so that merging does not bring them back. */
    val deleted: Set<String> = emptySet(),
) {
    @Serializable
    data class WalkRecord(val id: String, val start: Long, val end: Long, val fixes: PackedFixes)

    @Serializable
    data class AreaRecord(val id: String, val name: String, val created: Long, val rings: List<List<Double>>)

    /** Merging both ways means a backup can never be overwritten by an emptier phone. */
    fun merge(other: Backup): Backup {
        val gone = deleted + other.deleted
        return Backup(
            walks = (walks + other.walks).distinctBy { it.id }.filter { it.id !in gone }.sortedBy { it.start },
            areas = (areas + other.areas).distinctBy { it.id }.filter { it.id !in gone }.sortedBy { it.created },
            deleted = gone,
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun write(out: OutputStream) = GZIPOutputStream(out).use { json.encodeToStream(this, it) }

    companion object {
        const val VERSION = 1
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        @OptIn(ExperimentalSerializationApi::class)
        fun read(input: InputStream): Backup {
            val b = GZIPInputStream(input).use { json.decodeFromStream<Backup>(it) }
            // Merging would drop what a newer version added, and then upload the result.
            check(b.version <= VERSION) { "This backup was made by a newer version of the app" }
            return b
        }
    }
}

/** Readings as differences from the one before, which compress to a few bytes each. */
@Serializable
data class PackedFixes(val t: List<Long>, val lat: List<Int>, val lon: List<Int>, val acc: List<Int>) {
    fun unpack(): List<Fix> {
        var time = 0L
        var a = 0
        var o = 0
        return t.indices.map { i ->
            time += t[i]; a += lat[i]; o += lon[i]
            Fix(time, a / SCALE, o / SCALE, acc[i].toFloat())
        }
    }

    companion object {
        private const val SCALE = 1e6

        fun pack(fixes: List<Fix>): PackedFixes {
            val lat = fixes.map { (it.lat * SCALE).roundToInt() }
            val lon = fixes.map { (it.lon * SCALE).roundToInt() }
            fun List<Int>.deltas() = mapIndexed { i, v -> if (i == 0) v else v - this[i - 1] }
            return PackedFixes(
                fixes.mapIndexed { i, f -> if (i == 0) f.time else f.time - fixes[i - 1].time },
                lat.deltas(), lon.deltas(), fixes.map { it.accuracy.roundToInt() },
            )
        }
    }
}
