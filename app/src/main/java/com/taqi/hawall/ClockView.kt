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
 * The "christmas" theme adds a light garland, a tree, gifts and static snow, all drawn with Canvas;
 * only with clock_snow on does it redraw at ~8 fps (40 falling flakes + twinkling bulbs).
 */
class ClockView(context: Context) : View(context) {

    data class Card(val title: String, val value: String, val unit: String, val extra: String, val sub: String, val icon: String)

    private data class Theme(val bg: Int, val bg2: Int, val glow1: Int, val glow2: Int)

    private val themes = mapOf(
        "midnight" to Theme(c("#060b18"), c("#0d1a33"), Color.argb(56, 70, 120, 255), Color.argb(31, 120, 90, 255)),
        "forest" to Theme(c("#04100d"), c("#0a2420"), Color.argb(46, 40, 190, 150), Color.argb(20, 200, 170, 80)),
        "plum" to Theme(c("#0f0714"), c("#22102c"), Color.argb(51, 190, 80, 220), Color.argb(26, 255, 110, 140)),
        "ember" to Theme(c("#110a07"), c("#2a160d"), Color.argb(46, 255, 140, 60), Color.argb(20, 255, 90, 70)),
        "christmas" to Theme(c("#06140f"), c("#0c2a1f"), Color.argb(41, 220, 60, 60), Color.argb(26, 240, 190, 90)),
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

    /** Christmas + "snow" only: ~8 fps redraw for falling flakes and twinkling bulbs. */
    private var frame = 0
    private val anim = object : Runnable {
        override fun run() {
            if (!animating()) return
            frame++
            stepFlakes()
            invalidate()
            postDelayed(this, 125)
        }
    }

    private val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager

    private fun animating() = isShown && windowVisibility == VISIBLE && power.isInteractive &&
        Prefs(context).clockSnow && themeName() == "christmas"

    /** Restarts the minute tick and (if wanted) the animation; call after a settings change. */
    fun restart() {
        removeCallbacks(tick); removeCallbacks(anim)
        if (visibility == VISIBLE) { post(tick); post(anim) }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); restart() }
    override fun onDetachedFromWindow() { removeCallbacks(tick); removeCallbacks(anim); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        restart()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val name = themeName()
        val t = themes[name] ?: themes.getValue("midnight")
        val xmas = name == "christmas"

        // Background: deep diagonal gradient + two soft glows. The paint's alpha also scales a shader, so
        // reset it: otherwise the last card colour (alpha 14) made the background see-through.
        fill.color = Color.BLACK
        fill.shader = LinearGradient(w * .67f, 0f, w * .33f, h, t.bg2, t.bg, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill)
        val k = minOf(w / 1920f, h / 1200f)
        fill.shader = RadialGradient(w * .8f, h * .25f, 1000f * k, t.glow1, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = RadialGradient(w * .1f, h * .95f, 900f * k, t.glow2, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
        if (xmas) drawXmasBack(canvas, w, h, k)

        // Design grid is 1920×1200, centred and scaled; drift a few px per minute against burn-in.
        canvas.save()
        canvas.translate((w - 1920f * k) / 2 + drift * 4 * k, (h - 1200f * k) / 2 + drift * 3 * k)
        canvas.scale(k, k)
        drawClock(canvas)
        drawCards(canvas, AppState.clockCards)
        canvas.restore()
        if (xmas && flakes != null) drawFlakes(canvas, w, h)
    }

    /** "auto" = christmas from 20 Dec to 6 Jan, midnight otherwise. */
    private fun themeName(): String {
        val n = Prefs(context).clockTheme
        if (n != "auto") return n
        val cal = Calendar.getInstance()
        val m = cal.get(Calendar.MONTH); val d = cal.get(Calendar.DAY_OF_MONTH)
        return if ((m == Calendar.DECEMBER && d >= 20) || (m == Calendar.JANUARY && d <= 6)) "christmas" else "midnight"
    }

    // ---------------------------------------------------------------- christmas

    private val bulbColors = intArrayOf(c("#ff4d5e"), c("#ffcc4d"), c("#4ddc8c"), c("#5aa8ff"), c("#ff8a3d"))
    private val path = android.graphics.Path()

    /** Fixed "background" snow: 90 dots, same place every time (x, y in 0..1, radius, alpha). */
    private val dots: FloatArray = FloatArray(90 * 4).also { a ->
        var seed = 7L
        fun rnd(): Float { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return seed / 2147483647f }
        for (i in 0 until 90) { a[i * 4] = rnd(); a[i * 4 + 1] = rnd(); a[i * 4 + 2] = 1.5f + rnd() * 3.5f; a[i * 4 + 3] = .10f + rnd() * .25f }
    }

    /** Falling flakes (x, y in 0..1, radius, speed) — only allocated while animating. */
    private var flakes: FloatArray? = null

    private fun stepFlakes() {
        val f = flakes ?: FloatArray(40 * 4).also { a ->
            for (i in 0 until 40) { a[i * 4] = Math.random().toFloat(); a[i * 4 + 1] = Math.random().toFloat(); a[i * 4 + 2] = 2f + Math.random().toFloat() * 4f; a[i * 4 + 3] = .0015f + Math.random().toFloat() * .003f }
            flakes = a
        }
        for (i in 0 until 40) {
            f[i * 4 + 1] += f[i * 4 + 3]
            f[i * 4] += (Math.sin((frame + i * 13) / 18.0) * 0.0006).toFloat()
            if (f[i * 4 + 1] > 1.02f) { f[i * 4 + 1] = -0.02f; f[i * 4] = Math.random().toFloat() }
        }
    }

    private fun drawFlakes(cv: Canvas, w: Float, h: Float) {
        if (!animating()) { flakes = null; return }
        val f = flakes ?: return
        fill.color = Color.argb(150, 255, 255, 255)
        for (i in 0 until 40) cv.drawCircle(f[i * 4] * w, f[i * 4 + 1] * h, f[i * 4 + 2] * w / 1920f, fill)
    }

    private fun glow(cv: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Int) {
        fill.color = Color.BLACK
        fill.shader = RadialGradient(x, y, r, Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)),
            Color.TRANSPARENT, Shader.TileMode.CLAMP)
        cv.drawCircle(x, y, r, fill)
        fill.shader = null
    }

    /** Static snow, snowy ground, a light garland along the top and a tree with gifts bottom-right. */
    private fun drawXmasBack(cv: Canvas, w: Float, h: Float, k: Float) {
        val sx = w / 1920f; val sy = h / 1200f

        for (i in 0 until 90) {
            fill.color = Color.argb((dots[i * 4 + 3] * 255).toInt(), 255, 255, 255)
            cv.drawCircle(dots[i * 4] * w, dots[i * 4 + 1] * h, dots[i * 4 + 2] * k, fill)
        }

        // ground: two soft snow drifts
        fill.color = Color.argb(18, 235, 245, 255)
        path.reset(); path.moveTo(0f, h); path.lineTo(0f, 1130 * sy)
        path.quadTo(480 * sx, 1070 * sy, 960 * sx, 1120 * sy); path.quadTo(1440 * sx, 1165 * sy, w, 1095 * sy)
        path.lineTo(w, h); path.close(); cv.drawPath(path, fill)
        fill.color = Color.argb(26, 235, 245, 255)
        path.reset(); path.moveTo(900 * sx, h); path.quadTo(1400 * sx, 1105 * sy, w, 1140 * sy); path.lineTo(w, h); path.close()
        cv.drawPath(path, fill)

        // garland: three swoops of wire, nine bulbs each
        val twinkle = flakes != null
        stroke.color = Color.argb(230, 30, 50, 40); stroke.strokeWidth = 3f * k
        var n = 0
        for (s in 0 until 3) {
            val ax = s * 640f * sx; val bx = (s + 1) * 640f * sx; val y0 = -6f * sy; val sag = 110f * sy
            path.reset()
            var t = 0f
            while (t <= 1.001f) { val px = ax + (bx - ax) * t; val py = y0 + sag * 4 * t * (1 - t); if (t == 0f) path.moveTo(px, py) else path.lineTo(px, py); t += .02f }
            cv.drawPath(path, stroke)
            for (j in 1 until 10) {
                val tt = j / 10f
                val px = ax + (bx - ax) * tt; val py = y0 + sag * 4 * tt * (1 - tt)
                val col = bulbColors[n % bulbColors.size]
                val on = !twinkle || (n + frame / 6) % 4 != 0
                n++
                if (on) glow(cv, px, py + 14 * k, 46 * k, col, 102)
                fill.color = c("#2a3a30"); cv.drawRect(px - 6 * k, py - 2 * k, px + 6 * k, py + 8 * k, fill)
                fill.color = if (on) col else Color.argb(255, Color.red(col) / 2, Color.green(col) / 2, Color.blue(col) / 2)
                cv.drawOval(px - 9 * k, py + 6 * k, px + 9 * k, py + 34 * k, fill)
                fill.color = Color.argb(if (on) 140 else 60, 255, 255, 255)
                cv.drawOval(px - 5.5f * k, py + 10 * k, px - .5f * k, py + 20 * k, fill)
            }
        }

        // tree + gifts in the design grid (bottom-right, under the greeting)
        cv.save()
        cv.translate((w - 1920f * k) / 2, (h - 1200f * k) / 2)
        cv.scale(k, k)
        drawTree(cv, 1720f, 1135f, twinkle)
        gift(cv, 1560f, 1078f, 70f, 58f, c("#c8323f"), c("#ffd166"))
        gift(cv, 1800f, 1090f, 56f, 46f, c("#2e6fd1"), c("#f3f3f3"))
        cv.restore()
        stroke.strokeWidth = 2f
    }

    private fun drawTree(cv: Canvas, cx: Float, base: Float, twinkle: Boolean) {
        fill.color = c("#5a3a24"); cv.drawRect(cx - 16, base - 34, cx + 16, base + 6, fill)
        val tiers = arrayOf(floatArrayOf(base - 30, base - 170, 150f), floatArrayOf(base - 130, base - 260, 118f), floatArrayOf(base - 220, base - 340, 86f))
        fill.color = Color.BLACK
        for (tr in tiers) {
            val b = tr[0]; val t = tr[1]; val hw = tr[2]
            fill.shader = LinearGradient(cx, t, cx, b, c("#2fa865"), c("#14663d"), Shader.TileMode.CLAMP)
            path.reset(); path.moveTo(cx, t)
            path.quadTo(cx + hw * .55f, (t + b) / 2, cx + hw, b); path.quadTo(cx, b + 16, cx - hw, b)
            path.quadTo(cx - hw * .55f, (t + b) / 2, cx, t); path.close()
            cv.drawPath(path, fill)
            fill.shader = null
        }
        stroke.color = Color.argb(178, 255, 215, 120); stroke.strokeWidth = 3f
        for ((y, hw) in listOf(base - 80 to 120f, base - 180 to 92f, base - 270 to 62f)) {
            path.reset(); path.moveTo(cx - hw, y - 6); path.quadTo(cx, y + 22, cx + hw, y - 18); cv.drawPath(path, stroke)
        }
        val orn = arrayOf(
            floatArrayOf(-80f, -60f), floatArrayOf(60f, -95f), floatArrayOf(-20f, -120f), floatArrayOf(95f, -48f), floatArrayOf(-55f, -200f),
            floatArrayOf(40f, -170f), floatArrayOf(0f, -235f), floatArrayOf(-30f, -290f), floatArrayOf(25f, -300f),
        )
        val oc = intArrayOf(c("#ff4d5e"), c("#5aa8ff"), c("#ffcc4d"), c("#ffcc4d"), c("#4ddcff"), c("#ff4d5e"), c("#ff8a3d"), c("#ffcc4d"), c("#5aa8ff"))
        for (i in orn.indices) {
            val x = cx + orn[i][0]; val y = base + orn[i][1]
            if (!twinkle || (i + frame / 5) % 3 != 0) glow(cv, x, y, 22f, oc[i], 102)
            fill.color = oc[i]; cv.drawCircle(x, y, 9f, fill)
            fill.color = Color.argb(150, 255, 255, 255); cv.drawCircle(x - 3, y - 3, 3f, fill)
        }
        val sy = base - 350
        glow(cv, cx, sy, 60f, c("#ffd166"), 102)
        fill.color = c("#ffd166")
        path.reset()
        for (i in 0 until 10) {
            val r = if (i % 2 == 1) 11f else 26f; val a = -Math.PI / 2 + i * Math.PI / 5
            val px = cx + (r * Math.cos(a)).toFloat(); val py = sy + (r * Math.sin(a)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close(); cv.drawPath(path, fill)
    }

    private val bounds = android.graphics.Rect()

    /** Vector Santa hat (drawn in a 300×200 box around the band centre), tilted a bit to the left. */
    private fun santaHat(cv: Canvas, x: Float, y: Float, scale: Float) {
        cv.save(); cv.translate(x, y); cv.rotate(-11.5f); cv.scale(scale, scale)
        fill.color = Color.BLACK
        fill.shader = LinearGradient(-80f, -160f, 80f, 0f, c("#ff4b4b"), c("#b3161f"), Shader.TileMode.CLAMP)
        path.reset(); path.moveTo(-88f, -10f)
        path.cubicTo(-70f, -120f, 20f, -175f, 95f, -150f); path.cubicTo(130f, -138f, 150f, -100f, 150f, -70f)
        path.cubicTo(120f, -110f, 80f, -110f, 60f, -90f); path.cubicTo(70f, -60f, 82f, -30f, 88f, -10f); path.close()
        cv.drawPath(path, fill)
        fill.shader = null
        fill.color = Color.argb(46, 0, 0, 0)
        path.reset(); path.moveTo(20f, -12f); path.cubicTo(50f, -60f, 60f, -90f, 60f, -90f); path.cubicTo(80f, -50f, 85f, -30f, 88f, -10f); path.close()
        cv.drawPath(path, fill)
        fill.color = c("#f4f6f8"); cv.drawRoundRect(-100f, -30f, 100f, 14f, 22f, 22f, fill)
        fill.color = Color.argb(128, 180, 195, 210)
        var i = -80f; while (i <= 80f) { cv.drawCircle(i, 0f, 7f, fill); i += 26f }
        fill.color = Color.WHITE; cv.drawCircle(150f, -64f, 24f, fill)
        fill.color = Color.argb(153, 180, 195, 210); cv.drawCircle(156f, -58f, 10f, fill)
        cv.restore()
    }

    private fun gift(cv: Canvas, x: Float, y: Float, w: Float, h: Float, col: Int, rib: Int) {
        fill.color = col; cv.drawRect(x, y, x + w, y + h, fill)
        fill.color = rib
        cv.drawRect(x + w / 2 - 5, y, x + w / 2 + 5, y + h, fill)
        cv.drawRect(x, y + h * .35f, x + w, y + h * .35f + 8, fill)
        stroke.color = rib; stroke.strokeWidth = 5f
        for (sgn in intArrayOf(-1, 1)) {
            cv.save(); cv.rotate(sgn * 23f, x + w / 2 + sgn * 12, y - 8)
            cv.drawOval(x + w / 2 + sgn * 12 - 12, y - 16, x + w / 2 + sgn * 12 + 12, y, stroke)
            cv.restore()
        }
    }

    private fun drawClock(cv: Canvas) {
        val now = Date()
        val ar = Prefs(context).clockLanguage == "ar"
        val is24 = DateFormat.is24HourFormat(context)
        val right = 1790f
        val time = SimpleDateFormat(if (is24) "HH:mm" else "h:mm", Locale.US).format(now)

        text.textAlign = Paint.Align.RIGHT
        text.typeface = outfit; text.textSize = 300f; text.color = c("#f2f4f7"); text.letterSpacing = -0.015f
        val timeRight = if (is24) right else right - 55f
        cv.drawText(time, timeRight, 510f, text)
        if (themeName() == "christmas") {
            // Santa hat on the first digit
            val first = time.substring(0, 1)
            val x0 = timeRight - text.measureText(time)
            text.getTextBounds(first, 0, 1, bounds)
            santaHat(cv, x0 + text.measureText(first) * .48f, 510f + bounds.top + 12f, text.measureText(first) / 205f)
        }
        text.letterSpacing = 0f
        if (!is24) {
            val ampm = run {
                val am = Calendar.getInstance().get(Calendar.AM_PM) == Calendar.AM
                if (ar) (if (am) "ص" else "م") else (if (am) "AM" else "PM")
            }
            text.typeface = plexLight; text.textSize = 48f; text.color = c("#7a8794")
            cv.drawText(ampm, right, 355f, text)
        }
        text.typeface = plexLight; text.textSize = 58f; text.color = c("#aeb8c2")
        cv.drawText(rtl(SimpleDateFormat(if (ar) "EEEE، d MMMM" else "EEEE, d MMMM", if (ar) arabic else Locale.ENGLISH).format(now)), right, 640f, text)

        val xmas = themeName() == "christmas"
        val line = AppState.clockText.ifBlank { if (!xmas) greeting(ar) else if (ar) "ميلاد مجيد وكل عام وأنتم بخير" else "Merry Christmas and a Happy New Year" }
        text.typeface = plex; text.textSize = 34f; text.color = c(if (xmas) "#f2c66d" else "#5fc4cf")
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

    private fun greeting(ar: Boolean): String = when (val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> if (ar) "صباح الخير" else "Good morning"
        in 12..20 -> if (ar) "مساء الخير" else if (hour < 17) "Good afternoon" else "Good evening"
        else -> if (ar) "تصبح على خير" else "Good night"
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
