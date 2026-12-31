package dev.walkitall.app

import android.app.Application
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

class App : Application() {
    val store by lazy { Store(this) }
    val roads by lazy { RoadSource(store) }
    val prefs by lazy { Prefs(this) }

    /** What is happening in the background, for the progress strip; null when idle. */
    val progress = MutableStateFlow<String?>(null)

    override fun onCreate() {
        super.onCreate()
        Diagnostics.start(this)
    }
}

val Context.app get() = applicationContext as App

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("walkitall", Context.MODE_PRIVATE)

    var autoRecord: Boolean
        get() = p.getBoolean("auto", true)
        set(v) = p.edit().putBoolean("auto", v).apply()
    var backupOn: Boolean
        get() = p.getBoolean("backup", false)
        set(v) = p.edit().putBoolean("backup", v).apply()
    var lastBackup: Long
        get() = p.getLong("lastBackup", 0)
        set(v) = p.edit().putLong("lastBackup", v).apply()
    var lastExitSeen: Long
        get() = p.getLong("lastExitSeen", 0)
        set(v) = p.edit().putLong("lastExitSeen", v).apply()
    var backupError: String?
        get() = p.getString("backupError", null)
        set(v) = p.edit().putString("backupError", v).apply()
}
