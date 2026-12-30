package dev.walkitall.core

/**
 * Decides which OSM ways count: walkable streets, and paths that are not merely the pavement of a
 * street (those would count the same street twice).
 */
object RoadFilter {
    private val streets = setOf(
        "trunk", "trunk_link", "primary", "primary_link", "secondary", "secondary_link",
        "tertiary", "tertiary_link", "unclassified", "residential", "living_street", "road",
    )
    private val paths = setOf("pedestrian", "footway", "path", "steps", "track", "bridleway")
    private val allowed = setOf("yes", "designated", "permissive", "public", "official")
    private val forbidden = setOf("no", "private", "use_sidepath", "customers", "delivery")

    /** The highway values worth asking the server for. */
    val candidates: Set<String> = streets + paths + setOf("cycleway", "service")

    fun counts(tags: Map<String, String>): Boolean {
        val highway = tags["highway"] ?: return false
        val foot = tags["foot"]
        val footAllowed = foot in allowed
        if (foot in forbidden || tags["area"] == "yes" || tags["indoor"] == "yes") return false
        if (tags["access"] in forbidden && !footAllowed) return false
        if (tags["motorroad"] == "yes" && !footAllowed) return false
        return when (highway) {
            in streets -> true
            "service" -> tags["service"].let { it == "alley" || (it == null && tags["name"] != null) }
            "cycleway" -> footAllowed && "sidewalk" !in tags.values
            in paths -> tags["footway"] !in setOf("sidewalk", "crossing", "traffic_island", "access_aisle", "link") &&
                tags["path"] !in setOf("sidewalk", "crossing") && tags["is_sidepath"] != "yes"
            else -> false
        }
    }
}
