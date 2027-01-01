package dev.walkitall.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import dev.walkitall.core.Redact
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A log of how the app is doing, for test builds. It stays on the phone until the user shares it.
 *
 * It must not show where the user was: log counts, sizes and times, and never positions, names of
 * places, or the text of errors from parsers, which quote what they read. [Redact] is a second guard.
 */
object Diagnostics {
    val enabled get() = BuildConfig.DIAGNOSTICS

    private const val MAX_BYTES = 1_000_000L
    private val io = Executors.newSingleThreadExecutor { Thread(it, "diagnostics").apply { isDaemon = true } }
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT) // used on [io] only

    @Volatile private var folder: File? = null
    private val current get() = File(folder, "log.txt")
    private val previous get() = File(folder, "log-old.txt")

    /** Milliseconds since it was made. */
    class Timer {
        private val start = SystemClock.elapsedRealtime()
        val ms get() = SystemClock.elapsedRealtime() - start
    }

    fun start(app: App) {
        if (!enabled) return
        folder = File(app.filesDir, "diagnostics").apply { mkdirs() }
        log("process start", "version" to BuildConfig.VERSION_NAME)
        logExits(app)

        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            warn("CRASH on ${thread.name}", e)
            runCatching { io.submit {}.get(2, TimeUnit.SECONDS) }
            next?.uncaughtException(thread, e)
        }
    }

    fun log(event: String, vararg details: Pair<String, Any?>) {
        if (folder == null) return
        val now = Date()
        io.execute {
            try {
                if (current.length() > MAX_BYTES) current.renameTo(previous)
                current.appendText(Redact("${event}${details.joinToString("") { " ${it.first}=${it.second}" }}").let { "${stamp.format(now)} $it\n" })
            } catch (e: IOException) {
                Log.w(TAG, "Could not write the diagnostic log", e)
            }
        }
    }

    /** Also goes to the system log, in every build. */
    fun warn(what: String, e: Throwable? = null) {
        Log.w(TAG, what, e)
        log("WARNING $what", *(if (e == null) emptyArray() else arrayOf("error" to describe(e))))
    }

    /** Kinds of error and where they arose, without their messages. */
    private fun describe(e: Throwable): String = generateSequence(e) { it.cause }.take(4).joinToString(" caused by ") { t ->
        t.javaClass.name + t.stackTrace.take(12).joinToString("") { "\n    at $it" }
    }

    fun battery(c: Context): Int = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    /** Why the app was last ended: this shows crashes, freezes, and phones that stop background apps. */
    private fun logExits(app: App) {
        if (Build.VERSION.SDK_INT < 30) return
        val exits = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 20)
        val seen = app.prefs.lastExitSeen
        for (x in exits.filter { it.timestamp > seen }.sortedBy { it.timestamp }) {
            val reason = when (x.reason) {
                ApplicationExitInfo.REASON_ANR -> "froze"
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource use"
                ApplicationExitInfo.REASON_USER_REQUESTED -> "user or update"
                ApplicationExitInfo.REASON_USER_STOPPED -> "user stopped"
                ApplicationExitInfo.REASON_SIGNALED -> "killed by signal ${x.status}"
                ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission change"
                else -> "code ${x.reason}"
            }
            log("earlier exit", "minutesAgo" to (System.currentTimeMillis() - x.timestamp) / 60_000, "reason" to reason, "importance" to x.importance, "memoryMB" to x.pss / 1024)
        }
        exits.maxOfOrNull { it.timestamp }?.let { app.prefs.lastExitSeen = maxOf(seen, it) }
    }

    /** Saves the report in the phone's Downloads folder and returns its file name. Call it off the main thread. */
    fun saveReport(app: App): String {
        val name = "walk-it-all-report-${SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ROOT).format(Date())}.txt"
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1) // hidden from other apps until it is complete
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("No Downloads folder")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Downloads can't be written")).use { writeReport(app, it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
        return name
    }

    fun writeReport(app: App, out: OutputStream) {
        val memory = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        // Built on the log's own thread, so that everything logged so far is in it.
        val built = io.submit<String> {
            StringBuilder().also { w ->
                w.appendLine("Walk It All ${BuildConfig.VERSION_NAME}, ${stamp.format(Date())}")
                w.appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${memory.totalMem / 1_000_000} MB memory")
                w.appendLine("permissions: ${AutoRecord.permissions(app)}, auto-record: ${app.prefs.autoRecord}, backup: ${app.prefs.backupOn}")
                w.appendLine("data: ${app.store.counts()}")
                w.appendLine("\n== Log ==")
                for (f in listOf(previous, current)) if (f.exists()) f.forEachLine { w.appendLine(it) }
                w.appendLine("\n== System warnings since the app started ==")
                systemWarnings().forEach { w.appendLine(it) }
            }.toString()
        }
        val text = try {
            built.get()
        } catch (e: ExecutionException) {
            throw IOException("The report could not be put together", e)
        }
        out.write(text.toByteArray())
    }

    /** An app can read its own part of the system log, where the map library and Android report trouble. */
    private fun systemWarnings(): List<String> = try {
        val p = ProcessBuilder("logcat", "-d", "-v", "time", "--pid=${android.os.Process.myPid()}", "*:W").redirectErrorStream(true).start()
        p.inputStream.bufferedReader().useLines { lines ->
            // Messages of exceptions may quote map data, so only their kind is kept.
            lines.map { it.replace(EXCEPTION_TEXT, "$1") }.map { Redact(it) }.toList().takeLast(1000)
        }
    } catch (e: IOException) {
        listOf("Not available: ${e.javaClass.name}")
    }

    fun clear() { io.execute { current.delete(); previous.delete() } }

    private val EXCEPTION_TEXT = Regex("""((?:[a-z]\w*\.)+[A-Z]\w*(?:Exception|Error)): .*""")
    private const val TAG = "WalkItAll"
}
