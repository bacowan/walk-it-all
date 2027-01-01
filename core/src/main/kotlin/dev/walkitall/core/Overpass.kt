package dev.walkitall.core

import java.io.InputStream
import java.util.Locale
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

/** A named district offered for selection. [type] is "relation" or "way". */
@Serializable
data class District(val type: String, val id: Long, val name: String, val detail: String, val spanMeters: Double)

/** Queries for the Overpass API, and readers for its answers. */
object Overpass {
    class ServerException(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private class Response(val elements: List<Element> = emptyList(), val remark: String? = null)

    @Serializable
    private class Element(
        val type: String,
        val id: Long,
        val nodes: List<Long> = emptyList(),
        val geometry: List<Point?> = emptyList(),
        val tags: Map<String, String> = emptyMap(),
        val members: List<Member> = emptyList(),
        val bounds: Box? = null,
    )

    @Serializable
    private class Point(val lat: Double, val lon: Double)

    @Serializable
    private class Box(val minlat: Double, val minlon: Double, val maxlat: Double, val maxlon: Double)

    @Serializable
    private class Member(val type: String, val role: String = "", val geometry: List<Point?> = emptyList())

    fun roadsQuery(b: Bounds): String = "[out:json][timeout:90];" +
        "way[\"highway\"~\"^(${RoadFilter.candidates.joinToString("|")})$\"]" +
        "(${n(b.minLat)},${n(b.minLon)},${n(b.maxLat)},${n(b.maxLon)});out body geom;"

    fun districtsQuery(p: LatLon): String {
        val place = "[\"place\"~\"^(borough|suburb|quarter|neighbourhood|city|town|village|island)$\"][\"name\"]"
        return "[out:json][timeout:30];is_in(${n(p.lat)},${n(p.lon)})->.a;(" +
            "rel(pivot.a)[\"boundary\"=\"administrative\"][\"name\"];" +
            "rel(pivot.a)$place;way(pivot.a)$place;);out tags bb;"
    }

    fun outlineQuery(type: String, id: Long): String {
        require(type == "relation" || type == "way")
        return "[out:json][timeout:60];$type($id);out geom;"
    }

    fun parseRoads(input: InputStream): List<Way> {
        val roads = read(input).mapNotNull { e ->
            if (e.type != "way") return@mapNotNull null
            val counts = RoadFilter.counts(e.tags)
            if (!counts && e.tags["highway"] !in RoadFilter.ramps) return@mapNotNull null
            val points = e.geometry.filterNotNull()
            if (points.size != e.nodes.size || points.size < 2) return@mapNotNull null
            val way = Way(
                e.id, e.tags["name"], e.tags.getValue("highway"), e.nodes.toLongArray(),
                DoubleArray(points.size) { points[it].lat }, DoubleArray(points.size) { points[it].lon },
                oneway(e.tags), e.tags["ref"],
            )
            if (way.length > 0) Overpasses.Road(way, e.tags) to counts else null
        }
        val unwalkable = Overpasses.find(roads.map { it.first })
        return roads.filter { (road, counts) -> counts && road.way.id !in unwalkable }.map { it.first.way }
    }

    private fun oneway(tags: Map<String, String>): Int = when {
        // Opposite sides of a roundabout are not two sides of one road.
        tags["junction"] in setOf("roundabout", "circular") -> 0
        else -> when (tags["oneway"]) {
            "yes", "true", "1" -> 1
            "-1", "reverse" -> -1
            else -> 0
        }
    }

    /** Smallest first, since a tap most often means the neighbourhood and not the country. */
    fun parseDistricts(input: InputStream): List<District> = read(input).mapNotNull { e ->
        val name = e.tags["name"] ?: return@mapNotNull null
        val b = e.bounds ?: return@mapNotNull null
        val detail = e.tags["place"] ?: "level ${e.tags["admin_level"] ?: "?"} boundary"
        District(e.type, e.id, name, detail, distance(b.minlat, b.minlon, b.maxlat, b.maxlon))
    }.sortedBy { it.spanMeters }

    fun parseOutline(input: InputStream): Region? {
        val e = read(input).firstOrNull() ?: return null
        val lines = if (e.type == "way") listOf(e.geometry) else {
            e.members.filter { it.type == "way" && it.role in setOf("outer", "inner", "") }.map { it.geometry }
        }
        val rings = joinRings(lines.map { l -> l.filterNotNull().map { LatLon(it.lat, it.lon) } })
        return if (rings.isEmpty()) null else Region(rings)
    }

    /** Joins boundary pieces, given in any order and direction, end to end into closed rings. */
    internal fun joinRings(lines: List<List<LatLon>>): List<List<LatLon>> {
        val left = lines.filter { it.size >= 2 }.toMutableList()
        val out = ArrayList<List<LatLon>>()
        while (left.isNotEmpty()) {
            val ring = left.removeAt(left.lastIndex).toMutableList()
            while (ring.first() != ring.last()) {
                val i = left.indexOfFirst { it.first() == ring.last() || it.last() == ring.last() }
                if (i < 0) break
                val piece = left.removeAt(i)
                ring += (if (piece.first() == ring.last()) piece else piece.asReversed()).drop(1)
            }
            if (ring.size >= 4 && ring.first() == ring.last()) out += ring
        }
        return out
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun read(input: InputStream): List<Element> {
        val r = json.decodeFromStream<Response>(input)
        // Overpass reports a timeout or lack of memory in a remark, on an answer that is otherwise a success.
        if (r.remark?.contains("error", ignoreCase = true) == true) throw ServerException(r.remark)
        return r.elements
    }

    private fun n(v: Double) = String.format(Locale.ROOT, "%.7f", v)
}
