package com.taqi.hawall

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * OTA from Home Assistant: downloads an APK (e.g. /local/ha-wall.apk = HA's config/www folder)
 * and installs it silently with root. Android itself refuses an APK signed with another key.
 * After install the process is replaced and BootReceiver (MY_PACKAGE_REPLACED) reopens the kiosk.
 * Blocking: call off the main thread.
 */
object Updater {
    private const val TAG = "Updater"

    /** Returns a short result text for logs / toast. */
    fun update(context: Context, pathOrUrl: String): String {
        val prefs = Prefs(context)
        val url = when {
            pathOrUrl.startsWith("http") -> pathOrUrl
            pathOrUrl.isBlank() -> prefs.haUrl + "/local/ha-wall.apk"
            pathOrUrl.startsWith("/") -> prefs.haUrl + pathOrUrl
            else -> prefs.haUrl + "/" + pathOrUrl
        }
        val apk = File(context.cacheDir, "update.apk")
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            try {
                if (conn.responseCode != 200) return "Update download failed: HTTP ${conn.responseCode}"
                conn.inputStream.use { input -> apk.outputStream().use { input.copyTo(it) } }
            } finally {
                conn.disconnect()
            }
            val size = apk.length()
            if (size < 10_000) return "Update download too small ($size bytes)"
            Log.i(TAG, "Downloaded $size bytes from $url, installing")
            // Stream through stdin so system_server never has to read our private cache dir (SELinux).
            val ok = Root.run("pm install -r -S $size", stdin = apk, timeoutS = 180)
            return if (ok) "Update installed" else "Update needs root (su), or the APK was rejected"
        } catch (e: Exception) {
            return "Update failed: ${e.message}"
        } finally {
            apk.delete()
        }
    }
}
