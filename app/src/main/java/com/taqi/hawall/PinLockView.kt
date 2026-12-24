package com.taqi.hawall

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Child lock: a full-screen 2-digit keypad over the dashboard. Built only when the lock is on
 * (Settings → "PIN lock"), so it costs nothing on tablets that don't use it.
 *
 * After 5 wrong codes in a row the keypad waits 30 s, so random tapping can't find the code quickly.
 */
class PinLockView(context: Context, private val onUnlock: () -> Unit) : FrameLayout(context) {

    private val dots = TextView(context)
    private val title = TextView(context)
    private var entered = ""
    private var wrong = 0
    private var blockedUntil = 0L
    private val col = LinearLayout(context)

    private val arabic = Prefs(context).clockLanguage == "ar"
    private val PROMPT = if (arabic) "أدخل الرمز" else "Enter the code"
    private val WRONG = if (arabic) "رمز غلط" else "Wrong code"
    private val WAIT = if (arabic) "انتظر ٣٠ ثانية" else "Wait 30 seconds"

    init {
        setBackgroundColor(Color.rgb(11, 18, 38))   // same navy as the clock
        isClickable = true                          // swallow every touch: nothing reaches the page
        val font = runCatching { Typeface.createFromAsset(context.assets, "fonts/PlexArabic-Regular.ttf") }
            .getOrDefault(Typeface.DEFAULT)

        col.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        title.apply {
            text = PROMPT
            typeface = font
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            gravity = Gravity.CENTER
        }
        col.addView(title)
        dots.apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(24))
        }
        col.addView(dots)

        val grid = GridLayout(context).apply { columnCount = 3 }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "⌫")
        for (k in keys) {
            val size = dp(88)
            val b = TextView(context).apply {
                text = k
                typeface = font
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
                if (k.isNotEmpty()) {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(40, 255, 255, 255))
                    }
                    setOnClickListener { press(k) }
                }
            }
            grid.addView(b, GridLayout.LayoutParams().apply {
                width = size; height = size
                setMargins(dp(10), dp(10), dp(10), dp(10))
            })
        }
        col.addView(grid)
        addView(col, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        render()
    }

    /** Fresh keypad each time the lock comes back. */
    fun reset() {
        entered = ""
        render()
    }

    private fun press(k: String) {
        ScreenController.touch()
        val now = SystemClock.elapsedRealtime()
        if (now < blockedUntil) return
        if (k == "⌫") { entered = entered.dropLast(1); render(); return }
        if (entered.length >= 2) return
        entered += k
        render()
        if (entered.length < 2) return
        if (entered == Prefs(context).pinCode) {
            wrong = 0
            entered = ""
            render()
            onUnlock()
        } else {
            wrong++
            entered = ""
            if (wrong >= MAX_WRONG) {
                wrong = 0
                blockedUntil = now + BLOCK_MS
                title.text = WAIT
                postDelayed({ title.text = PROMPT }, BLOCK_MS)
            } else {
                title.text = WRONG
                postDelayed({ if (SystemClock.elapsedRealtime() >= blockedUntil) title.text = PROMPT }, 1_200)
            }
            col.animate().translationX(dp(12).toFloat()).setDuration(50).withEndAction {
                col.animate().translationX(0f).setDuration(50).start()
            }.start()
            render()
        }
    }

    private fun render() {
        dots.text = (0 until 2).joinToString("  ") { if (it < entered.length) "●" else "○" }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MAX_WRONG = 5
        private const val BLOCK_MS = 30_000L
    }
}
