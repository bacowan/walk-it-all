package dev.walkitall.core

/**
 * Decides which OSM ways count: walkable streets, and paths that are not merely the pavement of a
 * street (those would count the same street twice). [Overpasses] then removes what the tags don't show.
 */
object RoadFilter {
    internal val streets = setOf(
        "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "living_street", "road",
    )

    /** Slip roads: made for turning traffic, and beside a street that is walked instead. */
    internal val ramps = setOf("trunk_link", "primary_link", "secondary_link", "tertiary_link")
    internal val paths = setOf("pedestrian", "footway", "path", "steps", "track", "bridleway")
    private val allowed = setOf("yes", "designated", "permissive", "public", "official")
    private val forbidden = setOf("no", "private", "use_sidepath", "customers", "delivery")

    /** The highway values worth asking the server for. */
    val candidates: Set<String> = streets + ramps + paths + setOf("cycleway", "service")

    /** Whether the tags say outright that there is a place to walk. */
    internal fun welcomesWalkers(tags: Map<String, String>): Boolean = tags["foot"] in allowed ||
        listOf("sidewalk", "sidewalk:both", "sidewalk:left", "sidewalk:right").any { tags[it] in pavements }

    private val pavements = setOf("yes", "both", "left", "right", "separate")

    fun counts(tags: Map<String, String>): Boolean {
        val highway = tags["highway"] ?: return false
        val foot = tags["foot"]
        val footAllowed = foot in allowed
        if (foot in forbidden || tags["area"] == "yes" || tags["indoor"] == "yes") return false
        if (tags["access"] in forbidden && !footAllowed) return false
        if ((tags["motorroad"] == "yes" || tags["expressway"] == "yes") && !footAllowed) return false
        return when (highway) {
            in streets -> true
            in ramps -> welcomesWalkers(tags)
            "service" -> tags["service"].let { it == "alley" || (it == null && tags["name"] != null) }
            "cycleway" -> footAllowed && "sidewalk" !in tags.values
            in paths -> tags["footway"] !in setOf("sidewalk", "crossing", "traffic_island", "access_aisle", "link") &&
                tags["path"] !in setOf("sidewalk", "crossing") && tags["is_sidepath"] != "yes"
            else -> false
        }
    }
}
