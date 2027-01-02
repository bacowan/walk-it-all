package dev.walkitall.app

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import dev.walkitall.core.Cell
import dev.walkitall.core.Fix
import dev.walkitall.core.LatLon
import dev.walkitall.core.METERS_PER_DEGREE
import dev.walkitall.core.Region
import dev.walkitall.core.Way
import android.net.Uri
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.cos
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app from recorded fixes to a percentage, on a real SQLite database but without network or map view. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: App get() = ApplicationProvider.getApplicationContext()
    private val store get() = app.store

    @Before fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    private fun at(x: Double, y: Double) =
        LatLon(51.5 + y / METERS_PER_DEGREE, -0.1 + x / (METERS_PER_DEGREE * cos(Math.toRadians(51.5))))

    private fun street(id: Long, a: LatLon, b: LatLon) =
        Way(id, "Street $id", "residential", longArrayOf(id * 10, id * 10 + 1), doubleArrayOf(a.lat, b.lat), doubleArrayOf(a.lon, b.lon))

    private val square = Region(listOf(listOf(at(-50.0, -50.0), at(1050.0, -50.0), at(1050.0, 550.0), at(-50.0, 550.0))))

    /** Two streets of 1 km, with all the cells around them marked as downloaded. */
    private fun town() {
        val cells = Cell.covering(square.bounds.padded(3000.0))
        store.putRoads(cells, listOf(street(1, at(0.0, 0.0), at(1000.0, 0.0)), street(2, at(0.0, 500.0), at(1000.0, 500.0))), 1)
    }

    private fun record(meters: Int): String {
        val t0 = 1_760_000_000_000L
        val id = store.startWalk(t0)
        for (i in 0..meters / 7) at(i * 7.0, 2.0).let { store.addFix(id, Fix(t0 + i * 5000L, it.lat, it.lon, 8f)) }
        store.finishWalks(id)
        return id
    }

    private fun process() = runBlocking {
        assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<ProcessWorker>(app).build().doWork())
    }

    @Test fun `walk to percentage, then deletion`() {
        town()
        store.addArea("Town", square)
        val walk = record(500)
        process()
        val s = store.areas().single().stats!!
        assertEquals(2000.0, s.totalMeters, 2.0)
        assertEquals(500.0, s.walkedMeters, 15.0)
        assertEquals(Store.MATCHED, store.walks().single().state)
        assertEquals(1L, store.walkedWays().single().first.id)

        store.deleteWalk(walk, remember = true)
        process()
        assertEquals(0.0, store.areas().single().stats!!.walkedMeters)
        assertEquals(setOf(walk), store.export().deleted)
    }

    @Test fun `diagnostic report tells how it went but not where`() {
        town()
        store.addArea("Secretville", square)
        record(500)
        process()
        Diagnostics.warn("Something failed", IllegalArgumentException("near lat 51.50123 in Secretville"))
        val report = ByteArrayOutputStream().also { Diagnostics.writeReport(app, it) }.toString()
        for (s in listOf("walk matched", "areas measured", "WARNING Something failed", "IllegalArgumentException", "walk=1")) assertTrue(s in report, "no $s")
        for (s in listOf("51.5", "Secretville", "Street 1")) assertTrue(s !in report, "leaked $s")
    }

    @Test fun `report is saved in Downloads`() {
        val file = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "1"), file)
        val name = Diagnostics.saveReport(app)
        assertTrue(name.startsWith("walk-it-all-report-") && name.endsWith(".txt"), name)
        assertTrue("== Log ==" in file.toString())
    }

    @Test fun `pacing indoors is not a walk`() {
        town()
        record(100)
        process()
        assertTrue(store.walks().isEmpty())
        assertTrue(store.export().deleted.isEmpty())
    }

    @Test fun `backup restores onto an empty phone`() {
        town()
        store.addArea("Town", square)
        record(500)
        process()
        val before = store.areas().single()
        val backup = store.export()

        store.writableDatabase.run { for (t in listOf("walk", "fix", "coverage", "area", "deleted")) delete(t, null, null) }
        assertTrue(store.import(backup))
        process()
        assertEquals(before.stats!!.walkedMeters, store.areas().single().stats!!.walkedMeters, 1.0)
        assertEquals(backup, store.export())
        assertTrue(!store.import(backup), "a second import must find nothing new")
    }

    @Test fun `updated roads match old walks again`() {
        town()
        store.addArea("Town", square)
        record(500)
        process()
        // The walked street was redrawn as a new way, and the other one is gone.
        store.putRoads(square.cells(), listOf(street(3, at(0.0, 0.0), at(1000.0, 0.0))), 2)
        store.roadsRefreshed(square.bounds)
        process()
        assertEquals(0.5, store.areas().single().stats!!.fraction, 0.02)
        assertEquals(listOf(3L), store.ways(square.cells()).map { it.id })
    }

    @Test fun `update to the new road rules keeps walks and matches them again`() {
        town()
        store.addArea("Town", square)
        val walk = record(500)
        process()
        // The table as it was before.
        store.writableDatabase.execSQL("DROP TABLE way")
        store.writableDatabase.execSQL("CREATE TABLE way(id INTEGER PRIMARY KEY, name TEXT, kind TEXT NOT NULL, geom BLOB NOT NULL)")
        store.onUpgrade(store.writableDatabase, 2, 3)
        assertTrue(store.fetchedCells().isEmpty())
        town() // the download that follows
        process()
        assertEquals(listOf(walk to Store.MATCHED), store.walks().map { it.id to it.state })
        assertEquals(500.0, store.areas().single().stats!!.walkedMeters, 15.0)
    }

    @Test fun `update that only matches again keeps the roads`() {
        town()
        record(500)
        process()
        store.onUpgrade(store.writableDatabase, 3, 4)
        assertEquals(Store.TO_MATCH, store.walks().single().state)
        assertEquals(2, store.ways(square.cells()).size)
        process()
        assertEquals(Store.MATCHED, store.walks().single().state)
    }

    @Test fun `walking one side of a divided road is enough`() {
        fun side(id: Long, a: LatLon, b: LatLon) = Way(
            id, "High Road", "primary", longArrayOf(id * 10, id * 10 + 1), doubleArrayOf(a.lat, b.lat), doubleArrayOf(a.lon, b.lon), oneway = 1,
        )
        store.putRoads(
            Cell.covering(square.bounds.padded(3000.0)), listOf(side(1, at(0.0, 0.0), at(1000.0, 0.0)), side(2, at(1000.0, 30.0), at(0.0, 30.0))), 1,
        )
        store.addArea("Town", square)
        val walk = record(500)
        process()
        val s = store.areas().single().stats!!
        assertEquals(1000.0, s.totalMeters, 2.0)
        assertEquals(500.0, s.walkedMeters, 15.0)
        for ((way, covered) in store.walkedWays()) assertEquals(500.0, covered.length, 20.0, "way ${way.id}")
        assertEquals(2, store.walkedWays().size)
        store.deleteWalk(walk, remember = true)
        assertTrue(store.walkedWays().isEmpty())
    }

    @Test fun `permission card follows what is granted`() {
        compose.setContent {
            var p by rememberPermissions()
            if (!p.all) PermissionCard(p) { p = AutoRecord.permissions(app) }
        }
        fun grant(vararg permissions: String) {
            shadowOf(app).grantPermissions(*permissions)
            // As when a permission prompt or the system settings close.
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED).moveToState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
        }
        compose.onNodeWithText("Set up automatic recording").assertExists()
        grant(Manifest.permission.ACCESS_FINE_LOCATION)
        compose.onNodeWithText("Set up automatic recording").assertExists()
        grant(Manifest.permission.ACTIVITY_RECOGNITION)
        compose.onNodeWithText("Allow location all the time").assertExists()
        // The button must ask for the next step, and not again for the last one.
        compose.onNodeWithText("Continue").performClick()
        val asked = shadowOf(compose.activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), asked.requestedPermissions.toList())
        grant(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        compose.onNodeWithText("Continue").assertDoesNotExist()
    }

    @Test fun `screens show the results`() {
        town()
        store.addArea("Old Town", square)
        record(500)
        process()
        val vm = MainViewModel(app)
        vm.select(store.areas().single().id)
        var dark by mutableStateOf(false)
        compose.setContent {
            WalkItAllTheme(dark) {
                Surface {
                    Column {
                        MapCredit()
                        Row {
                            SmallFloatingActionButton({}) { Icon(Icons.Default.LocationOn, null) }
                            FilledTonalButton({}) { Text("Pick district") }
                        }
                        AreaCard(store.areas().single(), vm)
                        WalksScreen(vm)
                        SettingsScreen()
                    }
                }
            }
        }
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithText("0.5 km, 5 min").assertExists() }.isSuccess }
        compose.onNodeWithText("Back up to Google Drive").assertExists()
        // Set WALKITALL_SHOTS to a folder to look at the result.
        System.getenv("WALKITALL_SHOTS")?.let { dir ->
            for (name in listOf("light", "dark")) {
                dark = name == "dark"
                compose.waitForIdle()
                val v = compose.activity.window.decorView
                val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { v.draw(Canvas(b)) }
                File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
