package dev.walkitall.core

/** Takes out of a log line whatever could show where someone was. */
object Redact {
    // Addresses go down to the host: map tiles, for one, are named by their position.
    private val url = Regex("""(https?://[^/\s"?]+)[^\s"]*""")
    private val tile = Regex("""\b\d{1,2}/\d{1,7}/\d{1,7}\b""")
    // Not the seconds of a time such as 12:01:02.123.
    private val coordinate = Regex("""(?<!\d:)-?\b\d{1,3}\.\d{3,}""")

    operator fun invoke(text: String): String =
        text.replace(url, "$1/…").replace(tile, "#/#/#").replace(coordinate, "#")
}
