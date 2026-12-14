package com.taqi.hawall

import android.app.Application
import android.content.Context
import android.webkit.WebView

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // chrome://inspect from a PC over adb. Off in normal builds.
        WebView.setWebContentsDebuggingEnabled(BuildConfigShim.DEBUG)
        Health.init(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Health.memoryPressure(level)
    }
}

/**
 * Applies zoom and font size to the running dashboard, live (no restart needed:
 * font = WebView textZoom, zoom = rewritten viewport scale).
 */
fun applyZoomAndFont(@Suppress("UNUSED_PARAMETER") context: Context) {
    KioskActivity.current?.applyZoomAndFont()
}

/** Avoids enabling buildConfig generation just for one flag. */
internal object BuildConfigShim {
    const val DEBUG = false
}
