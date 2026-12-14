package com.taqi.hawall

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.format.DateFormat
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Idle screen: a large thin clock on black, Arabic date under it, a thin accent rule and an optional
 * line of text from HA (command_clock_text, e.g. the weather). One plain View, redrawn once a minute,
 * so it costs no RAM worth mentioning and no WebView work.
 * The block drifts a few pixels every minute so nothing sits on the same pixels for hours.
 */
class ClockView(context: Context) : View(context) {

    private val thin = Typeface.create("sans-serif-thin", Typeface.NORMAL)
    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)

    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = thin; color = Color.rgb(236, 236, 236); textAlign = Paint.Align.CENTER
    }
    private val ampmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = light; color = Color.rgb(140, 140, 140); textAlign = Paint.Align.LEFT
    }
    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = light; color = Color.rgb(170, 170, 170); textAlign = Paint.Align.CENTER
    }
    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(3, 169, 244); strokeWidth = 3f }
    private val infoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = light; color = Color.rgb(120, 190, 230); textAlign = Paint.Align.CENTER
    }

    private val arabic = Locale("ar", "IQ")
    private var driftX = 0f
    private var driftY = 0f

    private val tick = object : Runnable {
        override fun run() {
            // Burn-in care: wander inside a small box, one step per minute.
            val m = Calendar.getInstance().get(Calendar.MINUTE)
            driftX = ((m % 7) - 3) * width * 0.008f
            driftY = ((m % 5) - 2) * height * 0.01f
            invalidate()
            val now = System.currentTimeMillis()
            postDelayed(this, 60_000 - now % 60_000 + 50)
        }
    }

    init { setBackgroundColor(Color.BLACK) }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(tick); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        removeCallbacks(tick)
        if (visibility == VISIBLE) post(tick)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w == 0f) return
        val now = Date()
        val is24 = DateFormat.is24HourFormat(context)
        val time = SimpleDateFormat(if (is24) "HH:mm" else "h:mm", Locale.US).format(now)
        val ampm = if (is24) "" else SimpleDateFormat("a", arabic).format(now)   // ص / م
        val date = SimpleDateFormat("EEEE، d MMMM", arabic).format(now)
        val info = AppState.clockText

        val base = minOf(w, h * 1.6f)
        timePaint.textSize = base * 0.26f
        ampmPaint.textSize = base * 0.035f
        datePaint.textSize = base * 0.045f
        infoPaint.textSize = base * 0.038f

        val cx = w / 2 + driftX
        val cy = h * 0.46f + driftY
        canvas.drawText(time, cx, cy, timePaint)
        if (ampm.isNotEmpty()) {
            val tw = timePaint.measureText(time)
            canvas.drawText(ampm, cx + tw / 2 + base * 0.015f, cy - timePaint.textSize * 0.55f, ampmPaint)
        }
        val ruleY = cy + base * 0.06f
        canvas.drawLine(cx - base * 0.05f, ruleY, cx + base * 0.05f, ruleY, rulePaint)
        canvas.drawText(date, cx, ruleY + base * 0.085f, datePaint)
        if (info.isNotBlank()) canvas.drawText(info, cx, ruleY + base * 0.16f, infoPaint)
    }
}
