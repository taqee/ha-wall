package com.taqi.hawall

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.format.DateFormat
import android.view.View
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Idle screen ("cards" design): big clock + Arabic date + greeting on the right, up to three cards
 * on the left (weather, inside temperature, lights & switches …) fed by HA via command_clock_cards.
 *
 * Everything is drawn with Canvas once a minute: two gradients for the background, rounded rects,
 * text and the vector icons in [ClockIcons]. No bitmaps, no animation, no WebView → ~1–2 MB, mostly
 * the two bundled fonts (Outfit, IBM Plex Sans Arabic; OFL). The block drifts a few px per minute.
 */
class ClockView(context: Context) : View(context) {

    data class Card(val title: String, val value: String, val unit: String, val extra: String, val sub: String, val icon: String)

    private data class Theme(val bg: Int, val bg2: Int, val glow1: Int, val glow2: Int)

    private val themes = mapOf(
        "midnight" to Theme(c("#060b18"), c("#0d1a33"), Color.argb(56, 70, 120, 255), Color.argb(31, 120, 90, 255)),
        "forest" to Theme(c("#04100d"), c("#0a2420"), Color.argb(46, 40, 190, 150), Color.argb(20, 200, 170, 80)),
        "plum" to Theme(c("#0f0714"), c("#22102c"), Color.argb(51, 190, 80, 220), Color.argb(26, 255, 110, 140)),
        "ember" to Theme(c("#110a07"), c("#2a160d"), Color.argb(46, 255, 140, 60), Color.argb(20, 255, 90, 70)),
    )

    private val outfit: Typeface = font("fonts/Outfit.ttf", "'wght' 200")
    private val plexLight: Typeface = font("fonts/PlexArabic-Light.ttf", null)
    private val plex: Typeface = font("fonts/PlexArabic-Regular.ttf", null)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
    private val arabic = Locale("ar", "IQ")
    private var drift = 0f

    private val tick = object : Runnable {
        override fun run() {
            val m = Calendar.getInstance().get(Calendar.MINUTE)
            drift = ((m % 7) - 3).toFloat()
            invalidate()
            postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 50)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(tick); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        removeCallbacks(tick)
        if (visibility == VISIBLE) post(tick)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val prefs = Prefs(context)
        val t = themes[prefs.clockTheme] ?: themes.getValue("midnight")

        // Background: deep diagonal gradient + two soft glows.
        fill.shader = LinearGradient(w * .67f, 0f, w * .33f, h, t.bg2, t.bg, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill)
        val k = minOf(w / 1920f, h / 1200f)
        fill.shader = RadialGradient(w * .8f, h * .25f, 1000f * k, t.glow1, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = RadialGradient(w * .1f, h * .95f, 900f * k, t.glow2, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = null

        // Design grid is 1920×1200, centred and scaled; drift a few px per minute against burn-in.
        canvas.save()
        canvas.translate((w - 1920f * k) / 2 + drift * 4 * k, (h - 1200f * k) / 2 + drift * 3 * k)
        canvas.scale(k, k)
        drawClock(canvas)
        drawCards(canvas, AppState.clockCards)
        canvas.restore()
    }

    private fun drawClock(cv: Canvas) {
        val now = Date()
        val is24 = DateFormat.is24HourFormat(context)
        val right = 1790f
        val time = SimpleDateFormat(if (is24) "HH:mm" else "h:mm", Locale.US).format(now)

        text.textAlign = Paint.Align.RIGHT
        text.typeface = outfit; text.textSize = 300f; text.color = c("#f2f4f7"); text.letterSpacing = -0.015f
        val timeRight = if (is24) right else right - 55f
        cv.drawText(time, timeRight, 510f, text)
        text.letterSpacing = 0f
        if (!is24) {
            val ampm = if (Calendar.getInstance().get(Calendar.AM_PM) == Calendar.AM) "ص" else "م"
            text.typeface = plexLight; text.textSize = 48f; text.color = c("#7a8794")
            cv.drawText(ampm, right, 355f, text)
        }
        text.typeface = plexLight; text.textSize = 58f; text.color = c("#aeb8c2")
        cv.drawText(rtl(SimpleDateFormat("EEEE، d MMMM", arabic).format(now)), right, 640f, text)

        val line = AppState.clockText.ifBlank { greeting() }
        text.typeface = plex; text.textSize = 34f; text.color = c("#5fc4cf")
        cv.drawText(rtl(line), right, 732f, text)
    }

    private fun drawCards(cv: Canvas, cards: List<Card>) {
        val n = cards.size.coerceAtMost(3)
        if (n == 0) return
        val left = 130f; val cw = 640f; val ch = 243f; val gap = 28f
        var top = 600f - (n * ch + (n - 1) * gap) / 2
        for (card in cards.take(3)) {
            val r = RectF(left, top, left + cw, top + ch)
            fill.color = Color.argb(14, 255, 255, 255); cv.drawRoundRect(r, 36f, 36f, fill)
            stroke.color = Color.argb(20, 255, 255, 255); cv.drawRoundRect(r, 36f, 36f, stroke)

            // icon tile
            val icon = iconName(card.icon)
            val tile = RectF(left + 42f, top + (ch - 116f) / 2, left + 158f, top + (ch + 116f) / 2)
            fill.color = ClockIcons.tint(icon); cv.drawRoundRect(tile, 34f, 34f, fill)
            ClockIcons.draw(cv, icon, tile.left + 16f, tile.top + 16f, 84f)

            val tr = left + cw - 42f
            text.textAlign = Paint.Align.RIGHT
            text.typeface = plex; text.textSize = 30f; text.color = c("#7f8b97")
            cv.drawText(rtl(card.title), tr, top + 66f, text)

            if (hasArabic(card.value)) {
                text.typeface = plex; text.textSize = 50f; text.color = c("#ffe9b8")
                cv.drawText(rtl(card.value), tr, top + 145f, text)
            } else {
                // number + small unit, optional small extra (e.g. humidity) to its left
                var x = tr
                if (card.unit.isNotEmpty() && card.value != "—") {
                    text.typeface = outfit; text.textSize = 36f; text.color = c("#8994a0")
                    cv.drawText(card.unit, x, top + 125f, text); x -= text.measureText(card.unit) + 4f
                }
                text.typeface = outfit; text.textSize = 78f; text.color = c("#eef1f4")
                cv.drawText(card.value, x, top + 150f, text); x -= text.measureText(card.value) + 22f
                if (card.extra.isNotEmpty()) {
                    text.typeface = outfit; text.textSize = 32f; text.color = c("#8994a0")
                    cv.drawText(card.extra, x, top + 150f, text)
                }
            }
            text.typeface = plexLight; text.textSize = 30f; text.color = c("#9aa5b0")
            cv.drawText(rtl(card.sub), tr, top + 205f, text)
            top += ch + gap
        }
    }

    /** "weather:partlycloudy" → day/night weather icon; anything else is an icon name as is. */
    private fun iconName(raw: String): String {
        if (!raw.startsWith("weather:")) return raw
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return ClockIcons.forWeather(raw.removePrefix("weather:"), night = hour >= 18 || hour < 6)
    }

    private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "صباح الخير"
        in 12..20 -> "مساء الخير"
        else -> "تصبح على خير"
    }

    private fun hasArabic(s: String) = s.any { it in '؀'..'ۿ' }

    /** Embeds text as a right-to-left run so mixed Arabic/numbers come out in the right order. */
    private fun rtl(s: String) = if (hasArabic(s)) "‫$s‬" else s

    private fun font(path: String, variation: String?): Typeface = try {
        val b = Typeface.Builder(context.assets, path)
        if (variation != null) b.setFontVariationSettings(variation)
        b.build() ?: Typeface.DEFAULT
    } catch (_: Exception) { Typeface.DEFAULT }

    private fun c(hex: String) = Color.parseColor(hex)

    companion object {
        fun parseCards(json: String?): List<Card> = try {
            val a = JSONArray(json ?: "[]")
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                Card(
                    o.optString("title"), o.optString("value"), o.optString("unit"),
                    o.optString("extra"), o.optString("sub"), o.optString("icon", "home"),
                )
            }
        } catch (_: Exception) { emptyList() }
    }
}
