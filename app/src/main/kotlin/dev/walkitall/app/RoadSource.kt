package dev.walkitall.app

import dev.walkitall.core.Bounds
import dev.walkitall.core.Cell
import dev.walkitall.core.District
import dev.walkitall.core.LatLon
import dev.walkitall.core.Overpass
import dev.walkitall.core.Region
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Downloads OpenStreetMap data into the [store], one request at a time as the public server asks. */
class RoadSource(private val store: Store) {
    private val mutex = Mutex()
    private var fetched: Set<Cell>? = null

    /** Makes sure that [cells] are stored. With [refresh], downloads them again even if they are. */
    suspend fun ensure(cells: Collection<Cell>, refresh: Boolean = false, onProgress: (Int, Int) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            // Neighbouring cells share a request. The lock is let go between requests, so that
            // looking around the map is not held up by a large area.
            val blocks = cells.groupBy { (it.x shr 2) to (it.y shr 2) }.values.toList()
            blocks.forEachIndexed { i, block ->
                ensureActive()
                mutex.withLock {
                    val have = fetched ?: store.fetchedCells().also { fetched = it }
                    val need = if (refresh) block else block.filter { it !in have }
                    if (need.isNotEmpty()) {
                        onProgress(i + 1, blocks.size)
                        val b = Bounds.of(need.flatMap { listOf(LatLon(it.bounds.minLat, it.bounds.minLon), LatLon(it.bounds.maxLat, it.bounds.maxLon)) })
                        val download = Diagnostics.Timer()
                        val ways = post(Overpass.roadsQuery(b), Overpass::parseRoads)
                        val downloadMs = download.ms
                        val save = Diagnostics.Timer()
                        store.putRoads(need, ways, System.currentTimeMillis())
                        Diagnostics.log("roads downloaded", "cells" to need.size, "ways" to ways.size, "downloadMs" to downloadMs, "saveMs" to save.ms)
                        fetched = have + need
                    }
                }
            }
        }

    suspend fun districts(p: LatLon): List<District> =
        withContext(Dispatchers.IO) { mutex.withLock { post(Overpass.districtsQuery(p), Overpass::parseDistricts) } }

    suspend fun outline(d: District): Region? =
        withContext(Dispatchers.IO) { mutex.withLock { post(Overpass.outlineQuery(d.type, d.id), Overpass::parseOutline) } }

    private suspend fun <T> post(query: String, parse: (InputStream) -> T): T {
        for (attempt in 0..3) {
            val c = URL(ENDPOINT).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 20_000
                c.readTimeout = 120_000
                c.doOutput = true
                c.setRequestProperty("User-Agent", "WalkItAllAndroidApp/1.0")
                c.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray()) }
                val code = c.responseCode
                if (code != 200) Diagnostics.log("map server refused", "code" to code, "attempt" to attempt)
                when (code) {
                    200 -> return c.inputStream.buffered().use(parse)
                    429, 504 -> if (attempt == 3) throw IOException("The OpenStreetMap server is busy. Try again in a few minutes.")
                    else -> throw IOException("The OpenStreetMap server answered with error $code")
                }
            } catch (e: Overpass.ServerException) {
                Diagnostics.log("map server could not finish", "attempt" to attempt)
                if (attempt == 3) throw IOException("The OpenStreetMap server could not finish the request", e)
            } catch (e: IllegalArgumentException) { // not the JSON that was asked for
                throw IOException("The OpenStreetMap server sent an unreadable answer", e)
            } finally {
                c.disconnect()
            }
            delay(10_000L shl attempt)
        }
        error("unreachable")
    }

    private companion object {
        const val ENDPOINT = "https://overpass-api.de/api/interpreter"
    }
}
