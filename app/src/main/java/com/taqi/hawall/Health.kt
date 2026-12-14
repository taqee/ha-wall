package com.taqi.hawall

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Hang / crash diagnostics that end up in HA (the "App Health" sensor), so a freeze on a tablet on the
 * wall can be understood without adb:
 *
 *  - main-thread watchdog: a tiny thread pings the UI thread every second; if it doesn't answer for
 *    [HANG_MS], the UI thread's stack is captured, and the duration once it answers again;
 *  - WebView renderer hangs (counted by KioskActivity's render-process client);
 *  - why the previous process ended (Android 11+: ANR, low memory kill, crash … with the ANR trace);
 *  - our own uncaught exceptions;
 *  - memory pressure callbacks.
 *
 * Everything is a few counters and short strings in a separate SharedPreferences file; no RAM to speak of.
 */
object Health {
    private const val TAG = "Health"
    private const val HANG_MS = 5_000L
    private const val MAX_TEXT = 1_500

    private lateinit var sp: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastAck = SystemClock.uptimeMillis()
    @Volatile private var hangStart = 0L
    private var hangStack = ""

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences("health", Context.MODE_PRIVATE)
        readExitReason(context)
        installCrashHandler()
        startWatchdog()
    }

    // ---------------------------------------------------------------- main thread watchdog

    private fun startWatchdog() {
        val t = Thread({
            while (true) {
                try { Thread.sleep(1_000) } catch (_: InterruptedException) { return@Thread }
                main.post(ack)
                val now = SystemClock.uptimeMillis()
                if (hangStart == 0L && now - lastAck > HANG_MS) {
                    hangStart = lastAck
                    hangStack = Looper.getMainLooper().thread.stackTrace
                        .take(14).joinToString("\n") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                    Log.w(TAG, "UI thread blocked >${HANG_MS / 1000}s at\n$hangStack")
                }
            }
        }, "hawall-watchdog")
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    private val ack = Runnable {
        val now = SystemClock.uptimeMillis()
        val start = hangStart
        if (start != 0L) {
            hangStart = 0L
            val secs = ((now - start) / 1000).toInt()
            sp.edit()
                .putInt("main_hangs", sp.getInt("main_hangs", 0) + 1)
                .putString("last_hang", iso(System.currentTimeMillis() - (now - start)))
                .putInt("last_hang_seconds", secs)
                .putString("last_hang_where", hangStack.take(MAX_TEXT))
                .apply()
            AppState.changed()
        }
        lastAck = now
    }

    // ---------------------------------------------------------------- renderer / memory

    fun rendererUnresponsive() {
        sp.edit().putInt("renderer_hangs", sp.getInt("renderer_hangs", 0) + 1)
            .putString("last_renderer_hang", iso(System.currentTimeMillis())).apply()
        AppState.changed()
    }

    fun rendererKilled() {
        sp.edit().putInt("renderer_killed", sp.getInt("renderer_killed", 0) + 1).apply()
    }

    fun memoryPressure(level: Int) {
        val name = when {
            level >= 80 -> "complete"
            level >= 60 -> "moderate"
            level >= 40 -> "background"
            level >= 20 -> "ui_hidden"
            level >= 15 -> "running_critical"
            level >= 10 -> "running_low"
            else -> "running_moderate"
        }
        if (level == 20) return   // just "UI hidden", not memory pressure
        sp.edit().putInt("memory_pressure", sp.getInt("memory_pressure", 0) + 1)
            .putString("last_memory_pressure", "${iso(System.currentTimeMillis())} $name").apply()
        AppState.changed()
    }

    // ---------------------------------------------------------------- crashes / exit reasons

    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            try {
                sp.edit().putString("last_crash", "${iso(System.currentTimeMillis())} [${th.name}] ${Log.getStackTraceString(e).take(MAX_TEXT)}")
                    .commit()
            } catch (_: Throwable) { }
            prev?.uncaughtException(th, e)
        }
    }

    /** Android 11+: how did the previous run of this app end? Stored once per new exit record. */
    private fun readExitReason(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val am = context.getSystemService(ActivityManager::class.java)
            val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                .firstOrNull { it.processName == context.packageName } ?: return
            if (info.timestamp <= sp.getLong("last_exit_ts", 0L)) return
            var detail = info.description ?: ""
            if (info.reason == ApplicationExitInfo.REASON_ANR) {
                // The ANR trace: keep the main thread's part, that's where the hang is.
                val trace = info.traceInputStream?.bufferedReader()?.use { it.readText() } ?: ""
                val m = trace.indexOf("\"main\"")
                if (m >= 0) detail += "\n" + trace.substring(m).lineSequence().take(25).joinToString("\n")
            }
            sp.edit()
                .putLong("last_exit_ts", info.timestamp)
                .putString("last_exit", "${iso(info.timestamp)} ${reasonName(info.reason)}")
                .putString("last_exit_detail", detail.take(MAX_TEXT))
                .putInt("last_exit_pss_mb", (info.pss / 1024).toInt())
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "exit reasons: ${e.message}")
        }
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user_stopped"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource_usage"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission_change"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init_failure"
        ApplicationExitInfo.REASON_FREEZER -> "freezer"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "unknown($r)"
    }

    // ---------------------------------------------------------------- report

    fun reset() {
        if (::sp.isInitialized) sp.edit().clear().putLong("last_exit_ts", sp.getLong("last_exit_ts", 0L)).apply()
    }

    /** Total hangs seen (UI thread + WebView renderer); the sensor's state. */
    fun hangCount(): Int = if (!::sp.isInitialized) 0 else sp.getInt("main_hangs", 0) + sp.getInt("renderer_hangs", 0)

    fun attributes(): JSONObject {
        val o = JSONObject()
        if (!::sp.isInitialized) return o
        for (k in listOf("main_hangs", "renderer_hangs", "renderer_killed", "memory_pressure", "last_hang_seconds", "last_exit_pss_mb"))
            o.put(k, sp.getInt(k, 0))
        for (k in listOf("last_hang", "last_hang_where", "last_renderer_hang", "last_memory_pressure", "last_exit", "last_exit_detail", "last_crash"))
            o.put(k, sp.getString(k, "") ?: "")
        return o
    }

    private fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        .apply { timeZone = TimeZone.getDefault() }.format(Date(ms))
}
