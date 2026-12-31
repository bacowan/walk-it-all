package dev.walkitall.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.walkitall.core.Redact
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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

    /** Writes the report to share. Call it off the main thread. */
    fun report(app: App): File {
        val out = File(app.cacheDir, "reports").apply { mkdirs() }.resolve("walk-it-all-report.txt")
        val memory = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        io.submit {
            out.bufferedWriter().use { w ->
                w.appendLine("Walk It All ${BuildConfig.VERSION_NAME}, ${stamp.format(Date())}")
                w.appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${memory.totalMem / 1_000_000} MB memory")
                w.appendLine("permissions: ${AutoRecord.permissions(app)}, auto-record: ${app.prefs.autoRecord}, backup: ${app.prefs.backupOn}")
                w.appendLine("data: ${app.store.counts()}")
                w.appendLine("\n== Log ==")
                for (f in listOf(previous, current)) if (f.exists()) f.forEachLine(action = w::appendLine)
                w.appendLine("\n== System warnings since the app started ==")
                systemWarnings().forEach(w::appendLine)
            }
        }.get()
        return out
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
