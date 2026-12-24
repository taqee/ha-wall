package com.taqi.hawall

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import java.util.UUID

/** All persisted settings. Plain SharedPreferences, no extra deps. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("hawall", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    /** Base URL of Home Assistant, e.g. http://192.168.1.10:8123 (no trailing slash). */
    var haUrl: String
        get() = sp.getString("ha_url", "")!!.trim().trimEnd('/')
        set(v) = sp.edit().putString("ha_url", v.trim().trimEnd('/')).apply()

    /** Optional path to open, e.g. /dashboard-wall/0?kiosk */
    var dashboardPath: String
        get() = sp.getString("dash_path", "")!!.trim()
        set(v) = sp.edit().putString("dash_path", v.trim()).apply()

    /** Long-lived access token, used only for the one-time mobile_app registration. */
    var token: String
        get() = sp.getString("token", "")!!.trim()
        set(v) = sp.edit().putString("token", v.trim()).apply()

    var deviceName: String
        get() = sp.getString("device_name", null) ?: "Wall Tablet"
        set(v) = sp.edit().putString("device_name", v.trim()).apply()

    var webhookId: String?
        get() = sp.getString("webhook_id", null)
        set(v) = sp.edit().putString("webhook_id", v).apply()

    /** App version last accepted by HA's update_registration ("" = not yet). */
    var registeredVersion: String
        get() = sp.getString("registered_version", "") ?: ""
        set(v) = sp.edit().putString("registered_version", v).apply()

    var sensorsRegistered: Boolean
        get() = sp.getBoolean("sensors_registered", false)
        set(v) = sp.edit().putBoolean("sensors_registered", v).apply()

    var keepScreenOn: Boolean
        get() = sp.getBoolean("keep_screen_on", true)
        set(v) = sp.edit().putBoolean("keep_screen_on", v).apply()

    /** Full page reload every N hours to clear frontend memory growth. 0 = off. */
    var reloadHours: Int
        get() = sp.getInt("reload_hours", 12)
        set(v) = sp.edit().putInt("reload_hours", v.coerceIn(0, 168)).apply()

    /** Heartbeat interval for sensor updates, in minutes. */
    var heartbeatMinutes: Int
        get() = sp.getInt("heartbeat_min", 5)
        set(v) = sp.edit().putInt("heartbeat_min", v.coerceIn(1, 60)).apply()

    // ---- motion / screen
    var motionEnabled: Boolean
        get() = sp.getBoolean("motion_enabled", true)
        set(v) = sp.edit().putBoolean("motion_enabled", v).apply()

    /** When idle: true = show the clock (dimmed), false = turn the screen off. */
    var idleClock: Boolean
        get() = sp.getBoolean("idle_clock", true)
        set(v) = sp.edit().putBoolean("idle_clock", v).apply()

    /** Clock background: midnight / forest / plum / ember / christmas, or "auto" (christmas from
     *  20 Dec to 6 Jan, midnight otherwise). */
    var clockTheme: String
        get() = sp.getString("clock_theme", "midnight")!!
        set(v) = sp.edit().putString("clock_theme", v).apply()

    /** Language of the clock and the PIN keypad: "ar" or "en". Installs from before this setting stay Arabic. */
    var clockLanguage: String
        get() = sp.getString("clock_language", "ar")!!
        set(v) = sp.edit().putString("clock_language", if (v == "ar") "ar" else "en").apply()

    /** First start of a new install: follow the tablet's language. */
    fun initLanguage() {
        if (!isConfigured && !sp.contains("clock_language")) clockLanguage = java.util.Locale.getDefault().language
    }

    /** Christmas theme only: falling snow + twinkling lights at ~8 fps. Off = static decorations. */
    var clockSnow: Boolean
        get() = sp.getBoolean("clock_snow", false)
        set(v) = sp.edit().putBoolean("clock_snow", v).apply()

    /** Last cards JSON from HA, so the clock has them right after a restart. */
    var clockCardsJson: String
        get() = sp.getString("clock_cards", "[]")!!
        set(v) = sp.edit().putString("clock_cards", v).apply()

    /** Window brightness while the clock shows, 0..255. */
    var clockBrightness: Int
        get() = sp.getInt("clock_brightness", 12)
        set(v) = sp.edit().putInt("clock_brightness", v.coerceIn(0, 255)).apply()

    /** Night window "HH:mm" .. "HH:mm" (may wrap midnight). Inside it, idle = screen fully off and
     *  motion / hand wave don't wake it. Empty start = no night window. */
    var nightStart: String
        get() = sp.getString("night_start", "")!!
        set(v) = sp.edit().putString("night_start", v.trim()).apply()
    var nightEnd: String
        get() = sp.getString("night_end", "07:00")!!
        set(v) = sp.edit().putString("night_end", v.trim()).apply()

    val isNight: Boolean
        get() {
            val a = minutes(nightStart) ?: return false
            val b = minutes(nightEnd) ?: return false
            val c = java.util.Calendar.getInstance()
            val now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
            return if (a <= b) now in a until b else now >= a || now < b
        }

    private fun minutes(t: String): Int? {
        val p = t.split(":"); if (p.size != 2) return null
        val h = p[0].toIntOrNull() ?: return null; val m = p[1].toIntOrNull() ?: return null
        return if (h in 0..23 && m in 0..59) h * 60 + m else null
    }

    /** Wake the screen when a hand passes over the light sensor (sharp dip that recovers within ~1 s). */
    var waveWake: Boolean
        get() = sp.getBoolean("wave_wake", true)
        set(v) = sp.edit().putBoolean("wave_wake", v).apply()

    /** 1 (least sensitive) .. 100 (most sensitive). */
    var motionSensitivity: Int
        get() = sp.getInt("motion_sens", 60)
        set(v) = sp.edit().putInt("motion_sens", v.coerceIn(1, 100)).apply()

    var wakeOnMotion: Boolean
        get() = sp.getBoolean("wake_on_motion", true)
        set(v) = sp.edit().putBoolean("wake_on_motion", v).apply()

    /** Turn the screen off after this many seconds without motion or touch. 0 = never. */
    var screenOffSeconds: Int
        get() = sp.getInt("screen_off_s", 120)
        set(v) = sp.edit().putInt("screen_off_s", v.coerceIn(0, 86_400)).apply()

    /** true = real screen-off via Device Admin lockNow(); false = dim to black. */
    var fullScreenOff: Boolean
        get() = sp.getBoolean("full_off", true)
        set(v) = sp.edit().putBoolean("full_off", v).apply()

    /** Window brightness 0..255, or -1 for the system setting. */
    var brightness: Int
        get() = sp.getInt("brightness", -1)
        set(v) = sp.edit().putInt("brightness", v.coerceIn(-1, 255)).apply()

    /** Page zoom in percent (50..300). Applied live by rewriting the page viewport scale. */
    var zoomPercent: Int
        get() = sp.getInt("zoom", 100)
        set(v) { sp.edit().putInt("zoom", v.coerceIn(50, 300)).apply() }

    /** Text size in percent (50..300), independent of zoom. */
    var fontPercent: Int
        get() = sp.getInt("font", 100)
        set(v) = sp.edit().putInt("font", v.coerceIn(50, 300)).apply()

    /** Wi-Fi keep-alive: 0 = off, 1 = while screen on (default), 2 = always. */
    var keepAliveMode: Int
        get() = sp.getInt("keepalive_mode", 1)
        set(v) = sp.edit().putInt("keepalive_mode", v.coerceIn(0, 2)).apply()

    /** Floating mic button for HA Assist (voice commands). */
    var assistButton: Boolean
        get() = sp.getBoolean("assist_button", true)
        set(v) = sp.edit().putBoolean("assist_button", v).apply()

    /**
     * Wake word: stream the mic to HA so its wake word engine (openWakeWord add-on) can listen.
     * Off by default. Costs ~32 KB/s of LAN traffic, almost no RAM on the tablet.
     */
    var wakeWord: Boolean
        get() = sp.getBoolean("wake_word", false)
        set(v) = sp.edit().putBoolean("wake_word", v).apply()

    /** Assist pipeline id; empty = HA's preferred pipeline. */
    var assistPipeline: String
        get() = sp.getString("assist_pipeline", "")!!.trim()
        set(v) = sp.edit().putString("assist_pipeline", v.trim()).apply()

    /** Child lock: a 2-digit code is needed to use the dashboard after idle / clock / screen-off. Off by default. */
    var pinLock: Boolean
        get() = sp.getBoolean("pin_lock", false)
        set(v) = sp.edit().putBoolean("pin_lock", v).apply()

    /** Exactly 2 digits, e.g. "47". */
    var pinCode: String
        get() = sp.getString("pin_code", "")!!
        set(v) = sp.edit().putString("pin_code", v.trim()).apply()

    val isConfigured: Boolean get() = haUrl.startsWith("http")

    val startUrl: String
        get() {
            val p = dashboardPath
            return when {
                p.isEmpty() -> haUrl
                p.startsWith("/") -> haUrl + p
                else -> "$haUrl/$p"
            }
        }

    /** Stable per-install id; survives reinstalls on the same device via ANDROID_ID when available. */
    val deviceId: String
        @SuppressLint("HardwareIds")
        get() {
            sp.getString("device_id", null)?.let { return it }
            val aid = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
            val id = if (!aid.isNullOrBlank() && aid != "9774d56d682e549c") "hawall-$aid"
            else "hawall-" + UUID.randomUUID().toString()
            sp.edit().putString("device_id", id).apply()
            return id
        }

    fun clearRegistration() {
        sp.edit().remove("webhook_id").remove("registered_version").putBoolean("sensors_registered", false).apply()
    }

    companion object {
        val model: String get() = Build.MODEL ?: "Tablet"
        val manufacturer: String get() = Build.MANUFACTURER ?: "Android"
    }
}
