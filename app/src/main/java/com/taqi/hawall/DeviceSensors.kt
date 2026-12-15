package com.taqi.hawall

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One sensor as Home Assistant's mobile_app integration expects it. */
data class Sensor(
    val uniqueId: String,
    val name: String,
    val type: String,               // "sensor" or "binary_sensor"
    val state: Any,
    val icon: String,
    val deviceClass: String? = null,
    val unit: String? = null,
    val stateClass: String? = null,
    val entityCategory: String? = null,
    val attributes: JSONObject? = null,
) {
    fun registerJson(): JSONObject = JSONObject().apply {
        put("unique_id", uniqueId)
        put("name", name)
        put("type", type)
        put("state", state)
        put("icon", icon)
        deviceClass?.let { put("device_class", it) }
        unit?.let { put("unit_of_measurement", it) }
        stateClass?.let { put("state_class", it) }
        entityCategory?.let { put("entity_category", it) }
        attributes?.let { put("attributes", it) }
    }

    fun updateJson(): JSONObject = JSONObject().apply {
        put("unique_id", uniqueId)
        put("type", type)
        put("state", state)
        put("icon", icon)
        attributes?.let { put("attributes", it) }
    }
}

/** Snapshot of the battery, used both for change detection and for building sensors. */
data class BatterySnapshot(
    val level: Int,
    val status: Int,
    val plugged: Int,
    val health: Int,
    val tempC: Double,
    val voltageMv: Int,
)

object DeviceSensors {

    fun readBattery(context: Context, intent: Intent? = null): BatterySnapshot {
        val i = intent ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) Math.round(level * 100f / scale) else -1
        return BatterySnapshot(
            level = pct,
            status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1,
            plugged = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0,
            health = i?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1,
            tempC = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0,
            voltageMv = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0,
        )
    }

    fun all(context: Context, b: BatterySnapshot = readBattery(context)): List<Sensor> {
        val charging = b.status == BatteryManager.BATTERY_STATUS_CHARGING ||
            b.status == BatteryManager.BATTERY_STATUS_FULL
        val list = mutableListOf(
            Sensor(
                uniqueId = "battery_level", name = "Battery Level", type = "sensor",
                state = b.level, icon = batteryIcon(b.level, charging),
                deviceClass = "battery", unit = "%", stateClass = "measurement",
                entityCategory = "diagnostic",
                attributes = JSONObject().put("voltage_mv", b.voltageMv),
            ),
            Sensor(
                uniqueId = "battery_state", name = "Battery State", type = "sensor",
                state = statusText(b.status), icon = if (charging) "mdi:battery-charging" else "mdi:battery",
                entityCategory = "diagnostic",
            ),
            Sensor(
                uniqueId = "is_charging", name = "Is Charging", type = "binary_sensor",
                state = charging, icon = if (charging) "mdi:power-plug" else "mdi:power-plug-off",
                deviceClass = "battery_charging", entityCategory = "diagnostic",
            ),
            Sensor(
                uniqueId = "charger_type", name = "Charger Type", type = "sensor",
                state = pluggedText(b.plugged), icon = "mdi:power-plug",
                entityCategory = "diagnostic",
            ),
            Sensor(
                uniqueId = "battery_temperature", name = "Battery Temperature", type = "sensor",
                state = b.tempC, icon = "mdi:thermometer",
                deviceClass = "temperature", unit = "°C", stateClass = "measurement",
                entityCategory = "diagnostic",
            ),
            Sensor(
                uniqueId = "battery_health", name = "Battery Health", type = "sensor",
                state = healthText(b.health), icon = "mdi:battery-heart-variant",
                entityCategory = "diagnostic",
            ),
        )
        wifiRssi(context)?.let { rssi ->
            list += Sensor(
                uniqueId = "wifi_signal_strength", name = "WiFi Signal Strength", type = "sensor",
                state = rssi, icon = "mdi:wifi",
                deviceClass = "signal_strength", unit = "dBm", stateClass = "measurement",
                entityCategory = "diagnostic",
            )
        }
        val motion = AppState.motion
        list += Sensor(
            uniqueId = "motion", name = "Motion", type = "binary_sensor",
            state = motion, icon = if (motion) "mdi:motion-sensor" else "mdi:motion-sensor-off",
            deviceClass = "motion",
            attributes = JSONObject().put("camera", AppState.cameraStatus),
        )
        val screenOn = ScreenController.isScreenOn(context)
        list += Sensor(
            uniqueId = "screen_on", name = "Screen On", type = "binary_sensor",
            state = screenOn, icon = if (screenOn) "mdi:tablet" else "mdi:tablet-off",
            deviceClass = "power",
            attributes = JSONObject()
                .put("dimmed", AppState.dimmed)
                .put("clock", AppState.clockShown)
                .put("night", Prefs(context).isNight)
                .put("full_off_available", ScreenController.isAdminActive(context)),
        )
        list += Sensor(
            uniqueId = "command_channel", name = "Command Channel", type = "sensor",
            state = AppState.commandChannel, icon = "mdi:connection",
            entityCategory = "diagnostic",
            // Which WebView renders the dashboard (LineageOS updates it with each OTA).
            attributes = JSONObject().put("webview", webViewVersion()),
        )
        list += extras(context)
        return list
    }

    /** Sensors modelled on what Fully Kiosk exposes to HA, kept to cheap reads done at push time. */
    private fun extras(context: Context): List<Sensor> {
        val list = mutableListOf<Sensor>()

        // Dashboard: is the page actually up? (loading / loaded / error)
        list += Sensor(
            uniqueId = "dashboard", name = "Dashboard", type = "sensor",
            state = AppState.pageState,
            icon = when (AppState.pageState) {
                "loaded" -> "mdi:view-dashboard"
                "error" -> "mdi:view-dashboard-outline"
                else -> "mdi:progress-clock"
            },
            attributes = JSONObject()
                .put("url", AppState.currentUrl)
                .put("renderer_crashes", AppState.rendererCrashes)
                .put("watchdog_reloads", AppState.watchdogReloads)
                .put("ha_connected", AppState.haConnected)
                .put("update_result", AppState.updateResult),
        )

        // Hangs / crashes / why the app last died, see Health.
        list += Sensor(
            uniqueId = "app_health", name = "App Health", type = "sensor",
            state = Health.hangCount(), icon = "mdi:heart-pulse",
            entityCategory = "diagnostic",
            attributes = Health.attributes(),
        )

        // Ambient light, only if the tablet has the sensor.
        if (hasLightSensor(context)) {
            list += Sensor(
                uniqueId = "light_level", name = "Light Level", type = "sensor",
                state = AppState.lux?.let { Math.round(it) } ?: 0, icon = "mdi:brightness-5",
                deviceClass = "illuminance", unit = "lx", stateClass = "measurement",
            )
        }

        // Free RAM (what the WebView + HA frontend leave over).
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        list += Sensor(
            uniqueId = "memory_free", name = "Memory Free", type = "sensor",
            state = mi.availMem / MB, icon = "mdi:memory",
            deviceClass = "data_size", unit = "MB", stateClass = "measurement",
            entityCategory = "diagnostic",
            attributes = JSONObject()
                .put("total_mb", mi.totalMem / MB)
                .put("low_memory", mi.lowMemory),
        )

        // Thermal throttling state (Android 10+), no permission needed.
        if (Build.VERSION.SDK_INT >= 29) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val attrs = JSONObject()
            if (Build.VERSION.SDK_INT >= 30) {
                val h = runCatching { pm.getThermalHeadroom(0) }.getOrDefault(Float.NaN)
                if (!h.isNaN()) attrs.put("headroom", Math.round(h * 100) / 100.0)
            }
            list += Sensor(
                uniqueId = "thermal_status", name = "Thermal Status", type = "sensor",
                state = thermalText(pm.currentThermalStatus), icon = "mdi:thermometer-alert",
                entityCategory = "diagnostic", attributes = attrs,
            )
        }

        // Current app settings, so HA shows (and automations can read) what command_setting changed.
        val pr = Prefs(context)
        list += Sensor(
            uniqueId = "app_settings", name = "App Settings", type = "sensor",
            state = if (pr.idleClock) "clock" else "screen_off", icon = "mdi:cog",
            entityCategory = "diagnostic",
            attributes = JSONObject()
                .put("brightness", pr.brightness)
                .put("screen_off_seconds", pr.screenOffSeconds)
                .put("idle_clock", pr.idleClock)
                .put("clock_theme", pr.clockTheme)
                .put("clock_snow", pr.clockSnow)
                .put("clock_brightness", pr.clockBrightness)
                .put("night_start", pr.nightStart)
                .put("night_end", pr.nightEnd)
                .put("keepalive_mode", listOf("off", "screen_on", "always")[pr.keepAliveMode])
                .put("motion_enabled", pr.motionEnabled)
                .put("motion_sensitivity", pr.motionSensitivity)
                .put("wake_on_motion", pr.wakeOnMotion)
                .put("wave_wake", pr.waveWake)
                .put("full_screen_off", pr.fullScreenOff)
                .put("wake_word", pr.wakeWord)
                .put("reload_hours", pr.reloadHours)
                .put("heartbeat_minutes", pr.heartbeatMinutes)
                .put("zoom", pr.zoomPercent)
                .put("font", pr.fontPercent)
                .put("keep_screen_on", pr.keepScreenOn),
        )

        // When the tablet booted and when the app (re)started: handy to spot crashes/reboots.
        list += Sensor(
            uniqueId = "last_boot", name = "Last Boot", type = "sensor",
            state = iso(bootTime), icon = "mdi:restart",
            deviceClass = "timestamp", entityCategory = "diagnostic",
        )
        list += Sensor(
            uniqueId = "app_started", name = "App Started", type = "sensor",
            state = iso(AppState.appStartedAt), icon = "mdi:application-cog",
            deviceClass = "timestamp", entityCategory = "diagnostic",
            // The HA Wall integration reads this, so the version is right even if the
            // registration update (app_version) didn't get through.
            attributes = JSONObject().put("app_version", appVersionName(context)),
        )
        return list
    }

    private const val MB = 1024L * 1024L

    /** Computed once per process so it doesn't jitter by a second between pushes. */
    private val bootTime: Long by lazy {
        (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 1000 * 1000
    }

    private fun iso(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(ms))

    fun hasLightSensor(context: Context): Boolean =
        (context.getSystemService(Context.SENSOR_SERVICE) as SensorManager)
            .getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT) != null

    private fun thermalText(s: Int) = when (s) {
        PowerManager.THERMAL_STATUS_NONE -> "none"
        PowerManager.THERMAL_STATUS_LIGHT -> "light"
        PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
        PowerManager.THERMAL_STATUS_SEVERE -> "severe"
        PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
        else -> "unknown"
    }

    @Suppress("DEPRECATION")
    private fun webViewVersion(): String = try {
        android.webkit.WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "none"
    } catch (_: Throwable) {
        "unknown"
    }

    private fun wifiRssi(context: Context): Int? = try {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val rssi = wm.connectionInfo?.rssi
        if (rssi == null || rssi <= -127 || rssi >= 0) null else rssi
    } catch (_: Exception) { null }

    private fun statusText(s: Int) = when (s) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
        BatteryManager.BATTERY_STATUS_FULL -> "full"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not_charging"
        else -> "unknown"
    }

    private fun pluggedText(p: Int) = when (p) {
        BatteryManager.BATTERY_PLUGGED_AC -> "ac"
        BatteryManager.BATTERY_PLUGGED_USB -> "usb"
        BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
        0 -> "none"
        else -> "other"   // dock (API 33) and vendor values
    }

    private fun healthText(h: Int) = when (h) {
        BatteryManager.BATTERY_HEALTH_GOOD -> "good"
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
        BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
        BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failure"
        BatteryManager.BATTERY_HEALTH_COLD -> "cold"
        else -> "unknown"
    }

    private fun batteryIcon(level: Int, charging: Boolean): String {
        if (level < 0) return "mdi:battery-unknown"
        val step = (level / 10) * 10
        val base = if (charging) "mdi:battery-charging" else "mdi:battery"
        return when {
            step >= 100 -> if (charging) "mdi:battery-charging-100" else "mdi:battery"
            step < 10 -> if (charging) "mdi:battery-charging-outline" else "mdi:battery-outline"
            else -> "$base-$step"
        }
    }
}

internal fun appVersionName(context: Context): String = try {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
} catch (_: Exception) { "1.0" }
