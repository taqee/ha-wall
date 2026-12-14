package com.taqi.hawall

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * OTA from Home Assistant: downloads an APK (e.g. /local/ha-wall-44.apk = HA's config/www folder)
 * and installs it. Android itself refuses an APK signed with another key.
 *
 * - With root (su): silent `pm install`.
 * - Without root: a PackageInstaller session. Needs "Install unknown apps" allowed for HA Wall.
 *   On Android 12+ the update is unattended once HA Wall is the installer of record of itself
 *   (i.e. after the first update done this way); otherwise Android shows one "Update" prompt.
 *
 * After install the process is replaced and BootReceiver (MY_PACKAGE_REPLACED) reopens the kiosk.
 * Results go to AppState.updateResult, which HA sees on the Dashboard sensor.
 * Blocking: call off the main thread.
 */
object Updater {
    private const val TAG = "Updater"
    const val ACTION_STATUS = "com.taqi.hawall.INSTALL_STATUS"

    /** Android's install confirmation, waiting for the kiosk activity to show it. */
    @Volatile var pendingConfirm: Intent? = null

    /** Returns a short result text for logs / toast / HA. "installing" = handed to Android. */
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

            if (hasSu()) {
                // Stream through stdin so system_server never has to read our private cache dir (SELinux).
                if (Root.run("pm install -r -S $size", stdin = apk, timeoutS = 180)) return "Update installed"
                Log.w(TAG, "Root install failed, trying PackageInstaller")
            }
            return installWithSession(context, apk)
        } catch (e: Exception) {
            return "Update failed: ${e.message}"
        } finally {
            apk.delete()
        }
    }

    private fun hasSu(): Boolean =
        (System.getenv("PATH") ?: "/system/bin:/system/xbin").split(":").any { File(it, "su").exists() }

    private fun installWithSession(context: Context, apk: File): String {
        val pm = context.packageManager
        if (!pm.canRequestPackageInstalls()) {
            // One-time switch: Settings > Apps > HA Wall > Install unknown apps.
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return "Update blocked: allow 'Install unknown apps' for HA Wall on the tablet, then press Install again"
        }
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("ha-wall.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val status = PendingIntent.getBroadcast(
                context, id,
                Intent(context, InstallResultReceiver::class.java).setAction(ACTION_STATUS),
                flags,
            )
            session.commit(status.intentSender)
        }
        return "installing"
    }
}

/** PackageInstaller session results. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        Log.i("Updater", "Install status $status $msg")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android wants one confirmation (first update, or older Android). Show its dialog.
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                AppState.updateResult = "waiting for 'Update' tap on the tablet"
                Updater.pendingConfirm = confirm
                ScreenController.wake(context)
                // Show it from the foreground kiosk (background starts are blocked on Android 10+).
                // If the kiosk isn't up right now, its onResume shows it.
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    KioskActivity.current?.showPendingInstallPrompt()
                }
            }
            PackageInstaller.STATUS_SUCCESS -> AppState.updateResult = "Update installed"
            else -> AppState.updateResult = "Update failed: ${msg.ifBlank { "status $status" }}"
        }
        AppState.changed()
    }
}
