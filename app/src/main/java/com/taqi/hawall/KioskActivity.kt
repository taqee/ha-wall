package com.taqi.hawall

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView

/**
 * Full-screen Home Assistant dashboard on the system WebView (LineageOS ships its own
 * Chromium WebView, no Google services needed).
 * Retries with backoff on load errors, rebuilds the WebView if its renderer process dies,
 * reloads when the network comes back, and does an optional periodic full reload.
 *
 * Hidden settings: tap the bottom-right corner 5 times within 3 seconds.
 */
class KioskActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private lateinit var status: TextView
    private lateinit var dimOverlay: View
    private var webView: WebView? = null
    private var clock: ClockView? = null
    private var pinLock: PinLockView? = null
    /** True while the child lock is engaged (keypad shows whenever the clock isn't covering it). */
    private var locked = false
    private val imageCache by lazy { ImageCache(this) }
    @Volatile private var haUrl = ""
    private var micButton: android.widget.ImageButton? = null
    private var assistBubble: TextView? = null
    private val hideBubble = Runnable { assistBubble?.visibility = View.GONE }

    private var inError = false
    private var retryDelayMs = INITIAL_RETRY_MS
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    private val retry = Runnable { load(prefs.startUrl) }
    private val periodicReload = object : Runnable {
        override fun run() {
            Log.i(TAG, "Periodic reload")
            webView?.reload()
            schedulePeriodicReload()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        if (!prefs.isConfigured) {
            startActivity(Intent(this, SettingsActivity::class.java))
            finish()
            return
        }

        current = this
        showOverLockScreen()
        buildLayout()
        applyWindowFlags()
        askCameraPermissionIfNeeded()
        createWebView()
        lock()
        load(prefs.startUrl)
        watchNetwork()
        schedulePeriodicReload()
        main.postDelayed(watchdog, WATCHDOG_MS)
        SensorService.start(this, pushNow = true)
    }

    override fun onResume() {
        super.onResume()
        if (!::prefs.isInitialized || !prefs.isConfigured) return
        applyWindowFlags()
        webView?.onResume()
        webView?.resumeTimers()
        resumedNow = true
        showPendingInstallPrompt()
    }

    /**
     * Android's "Update this app?" confirmation. It must be started from this visible activity:
     * started from the install-result broadcast (background) it is silently blocked.
     */
    private var resumedNow = false

    fun showPendingInstallPrompt() {
        if (!resumedNow) return   // onResume will call again; a stopped activity can't start it
        val confirm = Updater.pendingConfirm ?: return
        Updater.pendingConfirm = null
        try {
            startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Log.i(TAG, "Showing install confirmation")
        } catch (e: Exception) {
            AppState.updateResult = "Update prompt couldn't open: ${e.message}"
            AppState.changed()
        }
    }

    override fun onPause() {
        resumedNow = false
        // Don't pause the WebView: HA keeps its websocket and stays live behind a screen-off.
        // Just make sure cookies (HA login) hit the disk.
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        if (current === this) current = null
        main.removeCallbacksAndMessages(null)
        netCallback?.let { cb ->
            runCatching { (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb) }
        }
        if (Assist.ui === assistUi) Assist.ui = null
        destroyWebView()
        super.onDestroy()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        ScreenController.touch()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            // Restart the service so it starts camera / wake word with the right foreground type.
            stopService(Intent(this, SensorService::class.java))
            SensorService.start(this, pushNow = true)
        }
    }

    // ---------------------------------------------------------------- screen control (called by service)

    fun setDimmed(dim: Boolean) {
        if (!::dimOverlay.isInitialized) return
        AppState.dimmed = dim
        dimOverlay.visibility = if (dim) View.VISIBLE else View.GONE
        applyBrightness()
        if (dim) lock() else ScreenController.touch()
    }

    fun showClock() {
        val c = clock ?: return
        AppState.clockShown = true
        c.visibility = View.VISIBLE
        lock()
        applyBrightness()
        AppState.changed()
    }

    fun hideClock() {
        val c = clock ?: return
        if (!AppState.clockShown) return
        AppState.clockShown = false
        c.visibility = View.GONE
        updateLockView()
        applyBrightness()
        AppState.changed()
    }

    // ---------------------------------------------------------------- child lock (2-digit code)

    /** Engages the lock if it's on in Settings. Called on start, idle, clock, dim and screen-off. */
    fun lock() {
        if (!prefs.pinLock || prefs.pinCode.length != 2) {
            if (locked) { locked = false; updateLockView() }
            return
        }
        if (!locked) pinLock?.reset()
        locked = true
        updateLockView()
    }

    private fun unlock() {
        locked = false
        updateLockView()
        ScreenController.touch()
    }

    private fun updateLockView() {
        if (!locked) { pinLock?.visibility = View.GONE; return }
        val v = pinLock ?: PinLockView(this) { unlock() }.also {
            // On top of everything (page, clock, mic, settings hot-corner).
            root.addView(it, FrameLayout.LayoutParams(MATCH, MATCH))
            pinLock = it
        }
        v.visibility = if (AppState.clockShown) View.GONE else View.VISIBLE
    }

    fun refreshClock() { clock?.restart() }

    /** After command_setting: window flags and the periodic reload follow the new values. */
    fun applySettings() {
        lock()
        applyWindowFlags()
        schedulePeriodicReload()
    }

    fun applyBrightness() {
        val lp = window.attributes
        lp.screenBrightness = when {
            AppState.dimmed -> 0f
            AppState.clockShown -> (prefs.clockBrightness / 255f).coerceIn(0.004f, 1f)
            prefs.brightness < 0 -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            else -> (prefs.brightness / 255f).coerceIn(0.01f, 1f)
        }
        window.attributes = lp
    }

    fun reloadPage() { webView?.reload() }

    /** Applies zoom + font size live (called after a setting change or a notify command). */
    fun applyZoomAndFont() {
        val wv = webView ?: return
        wv.settings.textZoom = prefs.fontPercent
        wv.evaluateJavascript(viewportJs(), null)
    }

    fun navigate(pathOrUrl: String) {
        val url = when {
            pathOrUrl.startsWith("http") -> pathOrUrl
            pathOrUrl.startsWith("/") -> prefs.haUrl + pathOrUrl
            else -> prefs.haUrl + "/" + pathOrUrl
        }
        load(url)
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
    }

    private fun askCameraPermissionIfNeeded() {
        val want = mutableListOf<String>()
        if (prefs.motionEnabled) want += Manifest.permission.CAMERA
        if (prefs.assistButton || prefs.wakeWord) want += Manifest.permission.RECORD_AUDIO
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQ_CAMERA)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Never leave the kiosk with Back; just navigate back inside HA.
        webView?.let { if (it.canGoBack()) it.goBack() }
    }

    // ---------------------------------------------------------------- layout

    private fun buildLayout() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        // The WebView is added at index 0 by createWebView(), under the overlays below.

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(235, 17, 17, 17))
            visibility = View.GONE
            text = "Reconnecting to Home Assistant…"
            setOnClickListener { retryNow() }
        }
        root.addView(status, FrameLayout.LayoutParams(MATCH, MATCH))

        // Black overlay for dim-mode "screen off"; a tap wakes it.
        dimOverlay = View(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
            setOnClickListener { setDimmed(false); AppState.changed() }
        }
        root.addView(dimOverlay, FrameLayout.LayoutParams(MATCH, MATCH))

        // Invisible hot-corner for the settings screen.
        val corner = View(this)
        val size = dp(56)
        val taps = LongArray(5)
        var idx = 0
        corner.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) {
                val now = SystemClock.uptimeMillis()
                taps[idx % taps.size] = now
                idx++
                val oldest = taps.minOrNull() ?: 0L
                if (idx >= taps.size && now - oldest < 3_000) {
                    idx = 0; taps.fill(0)
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
            }
            true
        }
        root.addView(corner, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.END))

        // Idle clock: above the page and the dim overlay, under the hot-corner / mic.
        clock = ClockView(this).apply {
            setBackgroundColor(Color.BLACK) // never let the dashboard show through
            visibility = View.GONE
            setOnClickListener { hideClock(); ScreenController.touch() }
        }
        root.addView(clock, root.indexOfChild(corner), FrameLayout.LayoutParams(MATCH, MATCH))

        if (prefs.assistButton) addAssistButton(size)
        Assist.init(this)
        Assist.ui = assistUi

        setContentView(root)
    }

    private fun applyWindowFlags() {
        if (prefs.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        applyBrightness()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }

    // ---------------------------------------------------------------- assist (voice)

    private fun addAssistButton(size: Int) {
        val margin = dp(16)
        val btn = android.widget.ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(MIC_IDLE)
            }
            alpha = 0.85f
            contentDescription = "Assist"
            setOnClickListener { startAssist() }
        }
        root.addView(btn, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(margin, 0, 0, margin)
        })
        val bubble = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(220, 30, 30, 30))
            }
            visibility = View.GONE
        }
        root.addView(bubble, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START).apply { setMargins(margin, 0, margin, size + margin * 2) })
        micButton = btn
        assistBubble = bubble
    }

    /** Mic button or command_assist. A second press cancels. */
    fun startAssist() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_CAMERA)
            return
        }
        ScreenController.touch()
        if (AppState.dimmed) { setDimmed(false); AppState.changed() }
        Assist.pushToTalk()
    }

    private val assistUi: (Assist.State, String?) -> Unit = { st, text -> onAssistState(st, text) }

    private fun onAssistState(state: Assist.State, text: String?) {
        ScreenController.touch()
        val color = when (state) {
            Assist.State.LISTENING -> MIC_LISTENING
            Assist.State.CONNECTING, Assist.State.THINKING, Assist.State.SPEAKING -> MIC_BUSY
            else -> MIC_IDLE
        }
        (micButton?.background as? android.graphics.drawable.GradientDrawable)?.setColor(color)
        val bubble = assistBubble ?: return
        main.removeCallbacks(hideBubble)
        val shown = text ?: when (state) {
            Assist.State.LISTENING -> "Listening…"
            Assist.State.CONNECTING -> "…"
            else -> null
        }
        if (shown != null) {
            bubble.text = shown
            bubble.visibility = View.VISIBLE
        }
        if (state == Assist.State.DONE || state == Assist.State.ERROR) main.postDelayed(hideBubble, 6_000)
    }

    // ---------------------------------------------------------------- webview

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun createWebView() {
        haUrl = prefs.haUrl
        imageCache   // create (and trim) on the main thread
        val wv = WebView(this)
        wv.setBackgroundColor(Color.BLACK)
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true            // HA keeps its auth tokens in localStorage
            @Suppress("DEPRECATION")
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false   // camera streams autoplay
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true              // honour the page's <meta viewport> (needed for zoom)
            loadWithOverviewMode = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = prefs.fontPercent
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = false
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false

            // Dashboard images (backgrounds etc.) from a disk cache, see ImageCache.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (haUrl.isEmpty()) null else imageCache.intercept(request, haUrl)

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                setPageState("loading", url)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(viewportJs(), null)
                if (!inError) {
                    status.visibility = View.GONE
                    retryDelayMs = INITIAL_RETRY_MS
                    setPageState("loaded", url)
                }
            }

            // HA is a single-page app: panel changes are history pushes, not page loads.
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (url != null && url != AppState.currentUrl) {
                    AppState.currentUrl = url
                    AppState.changed()
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                Log.w(TAG, "Load error ${error.errorCode} (${error.description}) for ${request.url}")
                showError()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                // 502/503 while HA restarts behind a proxy: treat like a connection error.
                if (request.isForMainFrame && response.statusCode >= 500) {
                    Log.w(TAG, "HTTP ${response.statusCode} for ${request.url}")
                    showError()
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.e(TAG, "WebView renderer gone (crash=${detail.didCrash()}), rebuilding")
                AppState.rendererCrashes++
                setPageState("error", null)
                rebuildWebView()
                return true   // we handled it; don't kill the app
            }
        }

        // Renderer hang (page JS stuck, touch does nothing): note it, and if it doesn't recover in
        // RENDERER_KILL_MS kill the renderer; onRenderProcessGone then rebuilds the WebView.
        if (Build.VERSION.SDK_INT >= 29) {
            wv.setWebViewRenderProcessClient(object : android.webkit.WebViewRenderProcessClient() {
                private var since = 0L
                override fun onRenderProcessUnresponsive(view: WebView, renderer: android.webkit.WebViewRenderProcess?) {
                    val now = SystemClock.elapsedRealtime()
                    if (since == 0L) { since = now; Health.rendererUnresponsive(); Log.w(TAG, "WebView renderer unresponsive") }
                    else if (now - since > RENDERER_KILL_MS && renderer != null) {
                        Log.e(TAG, "WebView renderer stuck ${(now - since) / 1000}s, killing it")
                        since = 0L
                        Health.rendererKilled()
                        renderer.terminate()
                    }
                }
                override fun onRenderProcessResponsive(view: WebView, renderer: android.webkit.WebViewRenderProcess?) { since = 0L }
            })
        }

        // A WebChromeClient makes alert()/confirm()/prompt() show as normal dialogs.
        wv.webChromeClient = object : WebChromeClient() {}

        // Rotation / resize: recompute the zoomed viewport width.
        wv.addOnLayoutChangeListener { v, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL && prefs.zoomPercent != 100) (v as WebView).evaluateJavascript(viewportJs(), null)
        }

        root.addView(wv, 0, FrameLayout.LayoutParams(MATCH, MATCH))
        webView = wv
    }

    private fun destroyWebView() {
        val wv = webView ?: return
        webView = null
        runCatching {
            root.removeView(wv)
            wv.stopLoading()
            wv.webChromeClient = null
            wv.destroy()
        }
    }

    private fun rebuildWebView() {
        main.post {
            destroyWebView()
            createWebView()
            load(prefs.startUrl)
        }
    }

    /**
     * Zoom like a browser's "page zoom": lays the page out on a narrower viewport and scales it up,
     * so cards get bigger without horizontal scrolling. Rewrites HA's <meta name=viewport>.
     */
    private fun viewportJs(): String {
        val pct = prefs.zoomPercent
        val content = if (pct == 100) {
            "width=device-width, initial-scale=1, user-scalable=no, viewport-fit=cover"
        } else {
            val z = pct / 100.0
            // Explicit CSS width = view width / zoom, so the scaled page exactly fills the screen.
            val px = webView?.width ?: 0
            val width = if (px > 0) "width=${(px / resources.displayMetrics.density / z).toInt()}, " else ""
            "${width}initial-scale=$z, minimum-scale=$z, maximum-scale=$z, user-scalable=no, viewport-fit=cover"
        }
        return """(function(){var m=document.querySelector('meta[name=viewport]');""" +
            """if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m);}""" +
            """if(m.getAttribute('content')!=='$content')m.setAttribute('content','$content');})();"""
    }

    private fun load(url: String) {
        inError = false
        main.removeCallbacks(retry)
        webView?.loadUrl(url)
    }

    /** Feeds the "Dashboard" sensor; pushes to HA only when the state actually changes. */
    private fun setPageState(state: String, url: String?) {
        url?.let { AppState.currentUrl = it }
        if (AppState.pageState != state) {
            AppState.pageState = state
            AppState.changed()
        }
    }

    private fun showError() {
        inError = true
        setPageState("error", null)
        status.text = "Reconnecting to Home Assistant…\n(retry in ${retryDelayMs / 1000}s — tap to retry now)"
        status.visibility = View.VISIBLE
        main.removeCallbacks(retry)
        main.postDelayed(retry, retryDelayMs)
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_MS)
    }

    private fun retryNow() {
        retryDelayMs = INITIAL_RETRY_MS
        load(prefs.startUrl)
    }

    // ---------------------------------------------------------------- watchdog

    private var badSince = 0L          // when the page first looked stuck/disconnected, 0 = fine
    private var probePending = false
    private var probeSentAt = 0L

    /**
     * Every 30 s asks the page whether HA's frontend is connected (hass.connected). If the page has been
     * stuck loading, disconnected or unresponsive for 2 minutes, reloads it. The clock (if showing) sits
     * above the WebView, so this happens silently behind it. A JS call that never returns = hung renderer
     * → the WebView is rebuilt.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            main.postDelayed(this, WATCHDOG_MS)
            val wv = webView ?: return
            val now = SystemClock.elapsedRealtime()
            if (probePending) {
                if (now - probeSentAt > 20_000) {
                    Log.w(TAG, "Watchdog: page unresponsive, rebuilding WebView")
                    probePending = false
                    watchdogFired("unresponsive", rebuild = true)
                }
                return
            }
            probePending = true
            probeSentAt = now
            wv.evaluateJavascript(PROBE_JS) { r ->
                probePending = false
                val state = r?.trim('"') ?: "err"
                // The HA login page has no <home-assistant>: never reload under someone typing a password.
                val ok = state == "ok" || AppState.currentUrl.contains("/auth/")
                AppState.haConnected = ok
                if (ok || inError) { badSince = 0L; return@evaluateJavascript }   // inError: retry loop handles it
                val t = SystemClock.elapsedRealtime()
                if (badSince == 0L) badSince = t
                if (t - badSince >= STUCK_MS) watchdogFired(state, rebuild = false)
            }
        }
    }

    private fun watchdogFired(reason: String, rebuild: Boolean) {
        Log.w(TAG, "Watchdog reload ($reason)")
        badSince = 0L
        AppState.watchdogReloads++
        AppState.changed()
        if (rebuild) rebuildWebView() else load(prefs.startUrl)
    }

    private fun schedulePeriodicReload() {
        main.removeCallbacks(periodicReload)
        val h = prefs.reloadHours
        if (h > 0) main.postDelayed(periodicReload, h * 3_600_000L)
    }

    private fun watchNetwork() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.postDelayed({ if (inError) retryNow() }, 2_000)
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 24) cm.registerDefaultNetworkCallback(cb)
            else cm.registerNetworkCallback(android.net.NetworkRequest.Builder().build(), cb)
            netCallback = cb
        } catch (e: Exception) {
            Log.w(TAG, "Network callback failed: ${e.message}")
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "Kiosk"
        private const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
        private const val INITIAL_RETRY_MS = 5_000L
        private const val MAX_RETRY_MS = 60_000L
        private const val REQ_CAMERA = 7
        private const val RENDERER_KILL_MS = 20_000L
        private const val WATCHDOG_MS = 30_000L
        private const val STUCK_MS = 120_000L
        /** "ok" = HA frontend connected; "disc" = loaded but websocket down; "nohass" = HA app not up. */
        private const val PROBE_JS = "(function(){try{var h=document.querySelector('home-assistant');" +
            "if(!h||!h.hass)return 'nohass';return h.hass.connected?'ok':'disc';}catch(e){return 'err';}})()"
        private val MIC_IDLE = Color.argb(200, 3, 169, 244)       // HA blue
        private val MIC_LISTENING = Color.argb(230, 229, 57, 53)  // red while the mic is open
        private val MIC_BUSY = Color.argb(200, 120, 120, 120)

        /** The running kiosk, so the service can dim / reload / navigate it. */
        @Volatile var current: KioskActivity? = null
            private set
    }
}
