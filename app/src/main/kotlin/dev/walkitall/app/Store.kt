package dev.walkitall.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.walkitall.core.AreaStats
import dev.walkitall.core.Backup
import dev.walkitall.core.Bounds
import dev.walkitall.core.Cell
import dev.walkitall.core.Fix
import dev.walkitall.core.Intervals
import dev.walkitall.core.LatLon
import dev.walkitall.core.PackedFixes
import dev.walkitall.core.Region
import dev.walkitall.core.Way
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class Walk(val id: String, val start: Long, val end: Long, val meters: Double, val state: Int)

/** [stats] is null until the roads in the area have been downloaded and measured. */
data class Area(val id: String, val name: String, val created: Long, val region: Region, val stats: AreaStats?)

/** The local database. Call it off the main thread. */
class Store(context: Context) : SQLiteOpenHelper(context, "walkitall.db", null, 4) {
    /** Goes up whenever walks, coverage or areas change. */
    val version = MutableStateFlow(0)
    private fun changed() = version.update { it + 1 }

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        // OpenStreetMap data: can be downloaded again.
        db.execSQL(CREATE_WAY)
        db.execSQL("CREATE TABLE way_cell(cell INTEGER NOT NULL, way INTEGER NOT NULL, PRIMARY KEY(cell, way)) WITHOUT ROWID")
        db.execSQL("CREATE INDEX way_cell_way ON way_cell(way)")
        db.execSQL("CREATE TABLE cell(id INTEGER PRIMARY KEY, fetched INTEGER NOT NULL)")
        // Recorded and chosen by the user: cannot be recreated.
        db.execSQL(
            "CREATE TABLE walk(id TEXT PRIMARY KEY, start INTEGER NOT NULL, end INTEGER NOT NULL, meters REAL NOT NULL, " +
                "state INTEGER NOT NULL, min_lat REAL, min_lon REAL, max_lat REAL, max_lon REAL)",
        )
        db.execSQL("CREATE TABLE fix(walk TEXT NOT NULL, t INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, acc REAL NOT NULL)")
        db.execSQL("CREATE INDEX fix_walk ON fix(walk, t)")
        db.execSQL("CREATE TABLE area(id TEXT PRIMARY KEY, name TEXT NOT NULL, created INTEGER NOT NULL, rings BLOB NOT NULL, total REAL, walked REAL)")
        db.execSQL("CREATE TABLE deleted(id TEXT PRIMARY KEY)")
        // Worked out from the two groups above.
        db.execSQL("CREATE TABLE coverage(walk TEXT NOT NULL, way INTEGER NOT NULL, spans BLOB NOT NULL, PRIMARY KEY(walk, way)) WITHOUT ROWID")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        // 2: which roads count has changed. 3: roads have a direction and a number.
        // Either way, download them again and match the walks to them.
        if (old < 3) {
            forgetRoads(db)
            db.execSQL("DROP TABLE way")
            db.execSQL(CREATE_WAY)
        }
        // 4: walks also cover what is right beside them. The roads are still good.
        rematch(db)
    }

    private fun forgetRoads(db: SQLiteDatabase) {
        for (t in listOf("way", "way_cell", "cell")) db.delete(t, null, null)
        rematch(db)
    }

    private fun rematch(db: SQLiteDatabase) = db.execSQL("UPDATE walk SET state = $TO_MATCH WHERE state = $MATCHED")

    private inline fun <T> tx(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            return block(db).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    private fun <T> rows(sql: String, vararg args: Any, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(map(c)) }
        }

    // Roads

    fun fetchedCells(): Set<Cell> = rows("SELECT id FROM cell") { Cell.fromKey(it.getLong(0)) }.toHashSet()

    /** Stores [ways] as the complete contents of [cells]. */
    fun putRoads(cells: Collection<Cell>, ways: List<Way>, now: Long) = tx { db ->
        for (c in cells) db.delete("way_cell", "cell = ${c.key}", null)
        for (w in ways) {
            val v = ContentValues().apply {
                put("id", w.id); put("name", w.name); put("kind", w.kind); put("geom", packWay(w)); put("oneway", w.oneway); put("ref", w.ref)
            }
            db.insertWithOnConflict("way", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            for (c in Cell.touching(w)) db.execSQL("INSERT OR IGNORE INTO way_cell VALUES(${c.key}, ${w.id})")
        }
        for (c in cells) db.execSQL("INSERT OR REPLACE INTO cell VALUES(${c.key}, $now)")
    }

    /** After a refresh: drops roads that no longer exist, and queues walks there to be matched again. */
    fun roadsRefreshed(b: Bounds) {
        tx { db ->
            db.execSQL("DELETE FROM way WHERE NOT EXISTS (SELECT 1 FROM way_cell WHERE way = way.id)")
            db.execSQL(
                "UPDATE walk SET state = $TO_MATCH WHERE state = $MATCHED AND max_lat >= ? AND min_lat <= ? AND max_lon >= ? AND min_lon <= ?",
                arrayOf(b.minLat, b.maxLat, b.minLon, b.maxLon),
            )
        }
    }

    fun ways(cell: Cell): List<Way> = rows(
        "SELECT $WAY_COLUMNS FROM way_cell JOIN way ON way.id = way_cell.way WHERE cell = ?", cell.key, map = ::readWay,
    )

    /** Only the one-way roads, which are what divided roads are made of. */
    fun oneWays(cells: Collection<Cell>): List<Way> {
        val seen = HashSet<Long>()
        return cells.flatMap { c ->
            rows("SELECT $WAY_COLUMNS FROM way_cell JOIN way ON way.id = way_cell.way WHERE cell = ? AND oneway != 0", c.key, map = ::readWay)
                .filter { seen.add(it.id) }
        }
    }

    fun ways(cells: Collection<Cell>): List<Way> {
        val seen = HashSet<Long>()
        return cells.flatMap { c -> ways(c).filter { seen.add(it.id) } }
    }

    // Walks

    fun startWalk(now: Long): String {
        val id = UUID.randomUUID().toString()
        writableDatabase.execSQL("INSERT INTO walk(id, start, end, meters, state) VALUES(?, ?, ?, 0, $RECORDING)", arrayOf<Any>(id, now, now))
        return id
    }

    fun addFix(walk: String, f: Fix) = tx { db ->
        putFix(db, walk, f)
        db.execSQL("UPDATE walk SET end = ? WHERE id = ?", arrayOf<Any>(f.time, walk))
    }

    private fun putFix(db: SQLiteDatabase, walk: String, f: Fix) = db.execSQL(
        "INSERT INTO fix VALUES(?, ?, ?, ?, ?)", arrayOf<Any>(walk, f.time, f.lat, f.lon, f.accuracy.toDouble()),
    )

    /** Ends [walk], or every unfinished one that a killed process left behind. */
    fun finishWalks(walk: String? = null) {
        if (walk == null) writableDatabase.execSQL("UPDATE walk SET state = $TO_MATCH WHERE state = $RECORDING")
        else writableDatabase.execSQL("UPDATE walk SET state = $TO_MATCH WHERE id = ?", arrayOf(walk))
        changed()
    }

    fun walks(): List<Walk> = rows("SELECT id, start, end, meters, state FROM walk ORDER BY start DESC") {
        Walk(it.getString(0), it.getLong(1), it.getLong(2), it.getDouble(3), it.getInt(4))
    }

    fun fixes(walk: String): List<Fix> = rows("SELECT t, lat, lon, acc FROM fix WHERE walk = ? ORDER BY t", walk) {
        Fix(it.getLong(0), it.getDouble(1), it.getDouble(2), it.getFloat(3))
    }

    fun putMatch(walk: String, meters: Double, bounds: Bounds, coverage: Map<Long, Intervals>) {
        tx { db ->
            db.delete("coverage", "walk = ?", arrayOf(walk))
            for ((way, spans) in coverage) {
                db.execSQL("INSERT INTO coverage VALUES(?, ?, ?)", arrayOf<Any>(walk, way, packDoubles(spans.flat)))
            }
            db.execSQL(
                "UPDATE walk SET state = $MATCHED, meters = ?, min_lat = ?, min_lon = ?, max_lat = ?, max_lon = ? WHERE id = ?",
                arrayOf<Any>(meters, bounds.minLat, bounds.minLon, bounds.maxLat, bounds.maxLon, walk),
            )
        }
        changed()
    }

    /** [remember] makes the deletion reach the backup too. */
    fun deleteWalk(id: String, remember: Boolean) {
        tx { db -> dropWalk(db, id); if (remember) db.execSQL("INSERT OR IGNORE INTO deleted VALUES(?)", arrayOf(id)) }
        changed()
    }

    private fun dropWalk(db: SQLiteDatabase, id: String) {
        for (t in listOf("fix", "coverage")) db.delete(t, "walk = ?", arrayOf(id))
        db.delete("walk", "id = ?", arrayOf(id))
    }

    /** Everything walked, over all walks, by way id. */
    fun coverage(): Map<Long, Intervals> {
        val all = HashMap<Long, Intervals>()
        rows("SELECT way, spans FROM coverage") { all.merge(it.getLong(0), Intervals.of(unpackDoubles(it.getBlob(1))), Intervals::plus) }
        return all
    }

    /** Every way with some coverage, and that coverage. */
    fun walkedWays(): List<Pair<Way, Intervals>> {
        val covered = coverage()
        return rows("SELECT $WAY_COLUMNS FROM way WHERE id IN (SELECT way FROM coverage)", map = ::readWay)
            .mapNotNull { w -> covered[w.id]?.let { w to it.tidied(w.length) } }
    }

    // Areas

    fun areas(): List<Area> = rows("SELECT id, name, created, rings, total, walked FROM area ORDER BY name COLLATE NOCASE") {
        Area(
            it.getString(0), it.getString(1), it.getLong(2), Region(unpackRings(it.getBlob(3))),
            if (it.isNull(4)) null else AreaStats(it.getDouble(4), it.getDouble(5)),
        )
    }

    fun addArea(name: String, region: Region): String {
        val id = UUID.randomUUID().toString()
        tx { db -> putArea(db, id, name, System.currentTimeMillis(), region) }
        changed()
        return id
    }

    private fun putArea(db: SQLiteDatabase, id: String, name: String, created: Long, region: Region) = db.execSQL(
        "INSERT OR IGNORE INTO area(id, name, created, rings) VALUES(?, ?, ?, ?)", arrayOf<Any>(id, name, created, packRings(region.rings)),
    )

    fun putStats(area: String, s: AreaStats) {
        writableDatabase.execSQL("UPDATE area SET total = ?, walked = ? WHERE id = ?", arrayOf<Any>(s.totalMeters, s.walkedMeters, area))
        changed()
    }

    fun deleteArea(id: String) {
        tx { db ->
            db.delete("area", "id = ?", arrayOf(id))
            db.execSQL("INSERT OR IGNORE INTO deleted VALUES(?)", arrayOf(id))
        }
        changed()
    }

    /** Sizes only, for diagnostics. */
    fun counts(): String = listOf("way", "cell", "walk", "fix", "coverage", "area").joinToString { t ->
        "$t=" + rows("SELECT COUNT(*) FROM $t") { it.getLong(0) }.single()
    } + ", database=${File(readableDatabase.path!!).length() / 1024} KB"

    // Backup

    fun export(): Backup = Backup(
        walks = walks().filter { it.state == MATCHED }.map { Backup.WalkRecord(it.id, it.start, it.end, PackedFixes.pack(fixes(it.id))) },
        areas = areas().map { a -> Backup.AreaRecord(a.id, a.name, a.created, a.region.rings.map { r -> r.flatMap { listOf(it.lat, it.lon) } }) },
        deleted = rows("SELECT id FROM deleted") { it.getString(0) }.toSet(),
    )

    /** Adds what [b] has and this phone lacks. Returns whether there is anything new to match. */
    fun import(b: Backup): Boolean {
        val have = walks().map { it.id }.toSet() + areas().map { it.id }
        var added = false
        tx { db ->
            for (id in b.deleted) {
                dropWalk(db, id)
                db.delete("area", "id = ?", arrayOf(id))
                db.execSQL("INSERT OR IGNORE INTO deleted VALUES(?)", arrayOf(id))
            }
            for (w in b.walks) if (w.id !in have && w.id !in b.deleted) {
                added = true
                db.execSQL("INSERT INTO walk(id, start, end, meters, state) VALUES(?, ?, ?, 0, $RESTORED)", arrayOf<Any>(w.id, w.start, w.end))
                for (f in w.fixes.unpack()) putFix(db, w.id, f)
            }
            for (a in b.areas) if (a.id !in have && a.id !in b.deleted) {
                added = true
                putArea(db, a.id, a.name, a.created, Region(a.rings.map { r -> r.chunked(2).map { LatLon(it[0], it[1]) } }))
            }
        }
        changed()
        return added
    }

    companion object {
        const val RECORDING = 0
        const val TO_MATCH = 1
        const val MATCHED = 2

        /** From a backup and still to be matched; it was a real walk then, so it is never dropped as noise. */
        const val RESTORED = 3

        private fun packDoubles(d: DoubleArray): ByteArray =
            ByteBuffer.allocate(d.size * 8).also { b -> d.forEach(b::putDouble) }.array()

        private fun unpackDoubles(a: ByteArray): DoubleArray =
            ByteBuffer.wrap(a).let { b -> DoubleArray(a.size / 8) { b.getDouble() } }

        private fun packWay(w: Way): ByteArray = ByteBuffer.allocate(w.size * 24).also { b ->
            for (i in 0 until w.size) b.putLong(w.nodes[i]).putDouble(w.lat[i]).putDouble(w.lon[i])
        }.array()

        private const val CREATE_WAY = "CREATE TABLE way(id INTEGER PRIMARY KEY, name TEXT, kind TEXT NOT NULL, geom BLOB NOT NULL, " +
            "oneway INTEGER NOT NULL, ref TEXT)"

        private const val WAY_COLUMNS = "way.id, name, kind, geom, oneway, ref"

        /** Takes [WAY_COLUMNS]. */
        private fun readWay(c: Cursor): Way {
            val blob = c.getBlob(3)
            val b = ByteBuffer.wrap(blob)
            val n = blob.size / 24
            val nodes = LongArray(n)
            val lat = DoubleArray(n)
            val lon = DoubleArray(n)
            for (i in 0 until n) { nodes[i] = b.getLong(); lat[i] = b.getDouble(); lon[i] = b.getDouble() }
            return Way(c.getLong(0), c.getString(1), c.getString(2), nodes, lat, lon, c.getInt(4), c.getString(5))
        }

        // Fixed-point, because a long boundary as doubles could outgrow the 2 MB limit on a row.
        private fun packRings(rings: List<List<LatLon>>): ByteArray =
            ByteBuffer.allocate(rings.sumOf { 4 + it.size * 8 }).also { b ->
                for (r in rings) {
                    b.putInt(r.size)
                    for (p in r) b.putInt((p.lat * 1e7).toInt()).putInt((p.lon * 1e7).toInt())
                }
            }.array()

        private fun unpackRings(a: ByteArray): List<List<LatLon>> {
            val b = ByteBuffer.wrap(a)
            return buildList { while (b.hasRemaining()) add(List(b.getInt()) { LatLon(b.getInt() / 1e7, b.getInt() / 1e7) }) }
        }
    }
}
