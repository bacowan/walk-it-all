package dev.walkitall.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import dev.walkitall.core.Fix
import dev.walkitall.core.TrackFilter
import dev.walkitall.core.distance
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the user has allowed, at the moment it was read. */
data class Permissions(val location: Boolean, val activity: Boolean, val background: Boolean) {
    val foreground get() = location && activity
    val all get() = foreground && background
}

/** Asks the system to say when walking starts, so that GPS can stay off the rest of the time. */
object AutoRecord {
    val foreground = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.ACTIVITY_RECOGNITION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun Context.has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    fun permissions(c: Context) = Permissions(
        location = c.has(Manifest.permission.ACCESS_FINE_LOCATION),
        activity = c.has(Manifest.permission.ACTIVITY_RECOGNITION),
        background = c.has(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
    )

    fun hasAll(c: Context) = permissions(c).all

    /** Safe to call at any time; does what the setting and the permissions allow. */
    @SuppressLint("MissingPermission")
    fun apply(c: Context) {
        val client = ActivityRecognition.getClient(c)
        // Mutable because the system adds the detected activity to it.
        val intent = PendingIntent.getBroadcast(
            c, 0, Intent(c, ActivityReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        if (!hasAll(c)) return
        if (!c.app.prefs.autoRecord) {
            client.removeActivityTransitionUpdates(intent)
            return
        }
        val transitions = listOf(
            DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.IN_VEHICLE, DetectedActivity.ON_BICYCLE,
        ).map {
            ActivityTransition.Builder().setActivityType(it)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
        }
        client.requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), intent)
            .addOnFailureListener { Diagnostics.warn("Could not watch for walking", it) }
    }
}

class ActivityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val latest = ActivityTransitionResult.extractResult(intent)?.transitionEvents?.lastOrNull() ?: return
        val age = SystemClock.elapsedRealtimeNanos() - latest.elapsedRealTimeNanos
        Diagnostics.log("activity detected", "type" to latest.activityType, "secondsAgo" to TimeUnit.NANOSECONDS.toSeconds(age))
        if (age > TimeUnit.MINUTES.toNanos(10)) return
        val service = Intent(context, WalkService::class.java)
        when (latest.activityType) {
            DetectedActivity.WALKING, DetectedActivity.RUNNING -> {
                if (!context.app.prefs.autoRecord || !AutoRecord.hasAll(context)) return
                try {
                    ContextCompat.startForegroundService(context, service)
                } catch (e: IllegalStateException) {
                    Diagnostics.warn("The system did not allow recording to start", e)
                }
            }
            else -> context.stopService(service)
        }
    }
}

/** The system forgets the request on a restart or an update of the app. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AutoRecord.apply(context)
        Work.process(context)
    }
}

/** Records GPS while walking, and stops by itself after a while without movement. */
class WalkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val client by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val incoming = Channel<Fix>(Channel.UNLIMITED)
    private var started = false
    @Volatile private var stopReason = "other activity or system"
    private var anchor: Fix? = null
    @Volatile private var lastMoved = 0L

    private val callback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            for (l in r.locations) incoming.trySend(Fix(l.time, l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else 999f))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopReason = "button"
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(this, 1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: RuntimeException) { // permission withdrawn, or start not allowed
            Diagnostics.warn("Could not start recording", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) begin()
        return START_STICKY // if the system kills the app during a walk, the rest is still recorded
    }

    @SuppressLint("MissingPermission")
    private fun begin() {
        started = true
        lastMoved = SystemClock.elapsedRealtime()
        live.value = emptyList()
        recording.value = true
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000)
            .setMinUpdateIntervalMillis(2_000).setMaxUpdateDelayMillis(0).build()
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
        val app = app
        // Not in this service's scope: readings already received are written even as the service stops.
        CoroutineScope(Dispatchers.IO).launch {
            val timer = Diagnostics.Timer()
            val battery = Diagnostics.battery(app)
            var good = 0
            var poor = 0
            var accuracy = 0.0
            var longestGap = 0L
            var last = 0L
            Diagnostics.log("recording started", "battery" to battery)
            var walk: String? = null
            for (f in incoming) {
                if (last != 0L) longestGap = maxOf(longestGap, f.time - last)
                last = f.time
                if (f.accuracy > TrackFilter.MAX_ACCURACY) { poor++; continue }
                good++
                accuracy += f.accuracy
                val id = walk ?: app.store.startWalk(f.time).also { walk = it }
                app.store.addFix(id, f)
                live.update { it + f }
                val a = anchor
                if (a == null || distance(a.lat, a.lon, f.lat, f.lon) > 25) {
                    anchor = f
                    lastMoved = SystemClock.elapsedRealtime()
                }
            }
            Diagnostics.log(
                "recording stopped", "reason" to stopReason, "minutes" to timer.ms / 60_000, "readings" to good, "poorReadings" to poor,
                "averageAccuracyM" to if (good == 0) "none" else (accuracy / good).toInt(), "longestGapS" to longestGap / 1000,
                "battery" to "$battery>${Diagnostics.battery(app)}",
            )
            walk?.let(app.store::finishWalks)
            recording.value = false
            live.value = emptyList()
            Work.process(app)
        }
        scope.launch {
            while (SystemClock.elapsedRealtime() - lastMoved < IDLE_MS) delay(30_000)
            stopReason = "stood still"
            stopSelf()
        }
    }

    override fun onDestroy() {
        client.removeLocationUpdates(callback)
        incoming.close()
        scope.cancel()
        super.onDestroy()
    }

    private fun notification() = run {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("walk", "Recording walks", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, WalkService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        NotificationCompat.Builder(this, "walk")
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Recording your walk")
            .setContentText("Stops by itself when you stop walking")
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val STOP = "stop"
        private val IDLE_MS = TimeUnit.MINUTES.toMillis(6)

        val recording = MutableStateFlow(false)

        /** The walk being recorded, for drawing on the map. */
        val live = MutableStateFlow<List<Fix>>(emptyList())
    }
}
