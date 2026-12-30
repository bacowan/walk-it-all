package dev.walkitall.app

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.walkitall.core.AreaCounter
import dev.walkitall.core.Bounds
import dev.walkitall.core.Cell
import dev.walkitall.core.Fix
import dev.walkitall.core.Intervals
import dev.walkitall.core.LatLon
import dev.walkitall.core.MapMatcher
import dev.walkitall.core.RoadGraph
import dev.walkitall.core.TrackFilter
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object Work {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Matches new walks to roads and measures the areas, now if possible or else once online. */
    fun process(c: Context) {
        WorkManager.getInstance(c).enqueueUniqueWork(
            "process", ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<ProcessWorker>().build(),
        )
    }

    fun processWhenOnline(c: Context) {
        val r = OneTimeWorkRequestBuilder<ProcessWorker>().setConstraints(online).addTag(ONLINE)
            .setInitialDelay(1, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
        WorkManager.getInstance(c).enqueueUniqueWork("process-online", ExistingWorkPolicy.KEEP, r)
    }

    fun backUp(c: Context) {
        if (!c.app.prefs.backupOn) return
        val r = OneTimeWorkRequestBuilder<BackupWorker>().setConstraints(online)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
        WorkManager.getInstance(c).enqueueUniqueWork("backup", ExistingWorkPolicy.APPEND_OR_REPLACE, r)
    }

    const val ONLINE = "online"
}

class ProcessWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = context.app
    private val store = app.store

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        lock.withLock {
            try {
                if (!WalkService.recording.value) store.finishWalks()
                for (w in store.walks()) if (w.state == Store.TO_MATCH || w.state == Store.RESTORED) {
                    ensureActive()
                    match(w)
                }
                measureAreas()
                Work.backUp(app)
                Result.success()
            } catch (e: IOException) {
                Log.w("WalkItAll", "Road data not available", e)
                if (Work.ONLINE in tags) Result.retry() else {
                    Work.processWhenOnline(app)
                    Result.success()
                }
            } finally {
                app.progress.value = null
            }
        }
    }

    private suspend fun match(w: Walk) {
        val tracks = TrackFilter.clean(store.fixes(w.id))
        val meters = tracks.sumOf(TrackFilter::length)
        // A new recording that went nowhere is someone pacing indoors.
        if (w.state == Store.TO_MATCH && w.meters == 0.0 && meters < MIN_WALK_METERS) {
            store.deleteWalk(w.id, remember = false)
            return
        }
        app.progress.value = "Matching your walk to the map"
        val covered = HashMap<Long, Intervals>()
        // In pieces, so that a day-long walk need not hold all its roads in memory. One reading is shared.
        for (track in tracks) for (piece in track.windowed(PIECE, PIECE - 1, partialWindows = true)) {
            if (piece.size < 2) continue
            val cells = cellsAlong(piece)
            app.roads.ensure(cells)
            for ((way, iv) in MapMatcher.match(piece, RoadGraph(store.ways(cells)))) covered.merge(way, iv, Intervals::plus)
        }
        val points = tracks.flatten().map { LatLon(it.lat, it.lon) }
        store.putMatch(w.id, meters, if (points.isEmpty()) Bounds(0.0, 0.0, 0.0, 0.0) else Bounds.of(points), covered)
    }

    private fun cellsAlong(fixes: List<Fix>): Set<Cell> = fixes.flatMapTo(HashSet()) {
        Cell.covering(Bounds(it.lat, it.lon, it.lat, it.lon).padded(100.0))
    }

    private suspend fun measureAreas() {
        val covered = store.coverage()
        for (a in store.areas()) {
            val cells = a.region.cells()
            app.roads.ensure(cells) { i, n -> app.progress.value = "Downloading roads in ${a.name} ($i of $n)" }
            val counter = AreaCounter(a.region)
            val seen = HashSet<Long>()
            for (c in cells) for (way in store.ways(c)) if (seen.add(way.id)) counter.add(way, covered[way.id]?.tidied(way.length))
            val stats = counter.stats()
            if (stats != a.stats) store.putStats(a.id, stats)
        }
    }

    private companion object {
        val lock = Mutex()
        const val MIN_WALK_METERS = 150.0
        const val PIECE = 400
    }
}

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.app.prefs
        return try {
            DriveBackup.sync(applicationContext)
            Result.success()
        } catch (e: IOException) {
            prefs.backupError = e.message ?: "No connection"
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        } catch (e: CancellationException) { // is an IllegalStateException too
            throw e
        } catch (e: IllegalStateException) { // needs the user: see the message
            prefs.backupError = e.message
            Result.failure()
        } catch (e: IllegalArgumentException) {
            // Never overwrite a file that can't be understood: it may be the only copy.
            prefs.backupError = "The backup in Google Drive can't be read"
            Result.failure()
        } finally {
            applicationContext.app.store.version.value++
        }
    }
}
