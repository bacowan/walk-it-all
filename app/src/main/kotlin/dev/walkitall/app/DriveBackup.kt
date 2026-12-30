package dev.walkitall.app

import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import dev.walkitall.core.Backup
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Keeps one compressed file in the app's own hidden folder in the user's Google Drive. The scope
 * used gives no access to any other file there.
 */
object DriveBackup {
    private const val FILE = "walk-it-all-backup.json.gz"
    private const val API = "https://www.googleapis.com"
    private val mutex = Mutex()

    /** Has a resolution to launch when the user must first choose an account or agree. */
    suspend fun authorize(c: Context): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.appdata"))).build()
        try {
            return Identity.getAuthorizationClient(c).authorize(request).await()
        } catch (e: ApiException) {
            throw when (e.statusCode) {
                CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT, CommonStatusCodes.INTERNAL_ERROR ->
                    IOException("Could not reach Google", e)
                else -> IllegalStateException("Google sign-in failed (code ${e.statusCode}). Check the Google Cloud setup in the README.", e)
            }
        }
    }

    /** Merges the phone and the backup in both directions. */
    suspend fun sync(c: Context) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val auth = authorize(c)
            val token = auth.accessToken
            check(!auth.hasResolution() && token != null) { "Sign in to Google again to continue backing up" }

            val store = c.app.store
            val list = call(token, "GET", "$API/drive/v3/files?spaces=appDataFolder&fields=files(id)&q=name%3D'$FILE'")
            val ids = JSONObject(String(list)).getJSONArray("files").let { a -> List(a.length()) { a.getJSONObject(it).getString("id") } }
            val remote = ids.map { Backup.read(call(token, "GET", "$API/drive/v3/files/$it?alt=media").inputStream()) }
                .reduceOrNull(Backup::merge)

            if (remote != null && store.import(remote)) Work.process(c)
            val merged = store.export().let { if (remote == null) it else it.merge(remote) }
            if (merged != remote || ids.size > 1) {
                val body = ByteArrayOutputStream().also { merged.write(it) }.toByteArray()
                val id = ids.firstOrNull() ?: create(token)
                call(token, "PATCH", "$API/upload/drive/v3/files/$id?uploadType=media", "application/gzip", body)
                // Two phones may each have made a file; everything is in the first one now.
                for (extra in ids.drop(1)) call(token, "DELETE", "$API/drive/v3/files/$extra")
            }
            c.app.prefs.lastBackup = System.currentTimeMillis()
            c.app.prefs.backupError = null
        }
    }

    private fun create(token: String): String {
        val meta = JSONObject().put("name", FILE).put("parents", org.json.JSONArray(listOf("appDataFolder")))
        val made = call(token, "POST", "$API/drive/v3/files?fields=id", "application/json", meta.toString().toByteArray())
        return JSONObject(String(made)).getString("id")
    }

    private fun call(token: String, method: String, url: String, type: String? = null, body: ByteArray? = null): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code == 403) {
                val why = c.errorStream?.use { String(it.readBytes()) }.orEmpty()
                check("accessNotConfigured" !in why) { "The Google Drive API is not enabled. See the Google Cloud setup in the README." }
            }
            if (code !in 200..299) throw IOException("Google Drive answered with error $code")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}
