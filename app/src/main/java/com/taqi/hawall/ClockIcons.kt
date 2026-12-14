package com.taqi.hawall

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.sin

/**
 * Duotone icons for the clock cards, drawn with plain shapes + gradients in a 64×64 box
 * (no bitmaps, no icon font). Names match what HA sends in command_clock_cards.
 */
object ClockIcons {

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val s = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    private fun c(hex: String) = Color.parseColor(hex)
    private fun lin(a: String, b: String, x0: Float, y0: Float, x1: Float, y1: Float) =
        LinearGradient(x0, y0, x1, y1, c(a), c(b), Shader.TileMode.CLAMP)

    /** Tile tint (very faint) that goes behind each icon. */
    fun tint(name: String): Int = when (name) {
        "sunny", "partly", "bulb", "bolt", "unlock" -> Color.argb(26, 255, 190, 90)
        "night", "partlynight", "lock" -> Color.argb(26, 160, 150, 255)
        "home", "toggle" -> Color.argb(26, 95, 224, 208)
        "rainy", "humidity", "snow" -> Color.argb(26, 90, 170, 255)
        else -> Color.argb(22, 200, 210, 225)
    }

    /** Maps an HA weather condition to an icon name. */
    fun forWeather(condition: String, night: Boolean): String = when (condition) {
        "sunny" -> if (night) "night" else "sunny"
        "clear-night" -> "night"
        "partlycloudy" -> if (night) "partlynight" else "partly"
        "cloudy", "windy", "windy-variant", "exceptional" -> "cloudy"
        "rainy", "pouring", "hail" -> "rainy"
        "lightning", "lightning-rainy" -> "storm"
        "snowy", "snowy-rainy" -> "snow"
        "fog" -> "fog"
        else -> condition
    }

    fun draw(canvas: Canvas, name: String, x: Float, y: Float, size: Float) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size / 64f, size / 64f)
        p.shader = null; s.shader = null
        p.color = Color.BLACK; s.color = Color.BLACK // opaque: the paint alpha also scales gradients
        when (name) {
            "sunny" -> sun(canvas, 32f, 32f, 12f)
            "night" -> moon(canvas, 32f, 30f, 15f)
            "partly" -> { sun(canvas, 24f, 24f, 10f); cloud(canvas, "#FFFFFF", "#AEB9C8", 4f, 6f, .95f) }
            "partlynight" -> { moon(canvas, 26f, 22f, 12f); cloud(canvas, "#FFFFFF", "#AEB9C8", 4f, 8f, .95f) }
            "cloudy" -> { cloud(canvas, "#C9D2E0", "#6E7B90", -6f, -6f, .9f); cloud(canvas, "#FFFFFF", "#AEB9C8", 4f, 4f, .95f) }
            "rainy" -> {
                cloud(canvas, "#FFFFFF", "#AEB9C8", 0f, -6f, 1f)
                s.strokeWidth = 4f; s.alpha = 255; s.shader = lin("#8FD3FF", "#3D8BFF", 0f, 46f, 0f, 58f)
                for ((dx, dy) in listOf(22f to 46f, 32f to 49f, 42f to 46f)) canvas.drawLine(dx, dy, dx - 4f, dy + 9f, s)
            }
            "storm" -> {
                cloud(canvas, "#C9D2E0", "#6E7B90", 0f, -6f, 1f)
                p.alpha = 255; p.shader = lin("#FFE57A", "#FFB21E", 0f, 38f, 0f, 62f)
                canvas.drawPath(poly(34f, 38f, 25f, 52f, 32f, 52f, 28f, 62f, 41f, 46f, 34f, 46f, 38f, 38f), p)
            }
            "snow" -> {
                cloud(canvas, "#FFFFFF", "#AEB9C8", 0f, -6f, 1f)
                p.color = c("#DDEEFF")
                for ((dx, dy) in listOf(22f to 50f, 32f to 55f, 42f to 50f)) canvas.drawCircle(dx, dy, 3.2f, p)
            }
            "fog" -> {
                p.alpha = 255; p.shader = lin("#E5EAF1", "#8F9AAB", 10f, 0f, 60f, 0f)
                for ((fx, fy, w) in listOf(Triple(14f, 22f, 50f), Triple(10f, 32f, 42f), Triple(16f, 42f, 48f)))
                    canvas.drawRoundRect(RectF(fx, fy, fx + w, fy + 5.5f), 2.75f, 2.75f, p)
            }
            "home" -> {
                p.alpha = 255; p.shader = lin("#7DF0DD", "#2FA8C8", 0f, 10f, 0f, 54f)
                canvas.drawPath(poly(32f, 10f, 55f, 29f, 50f, 30f, 50f, 54f, 14f, 54f, 14f, 30f, 9f, 29f), p)
                p.shader = null; p.color = Color.argb(140, 5, 20, 30)
                canvas.drawRoundRect(RectF(27f, 38f, 37f, 54f), 3f, 3f, p)
            }
            "humidity" -> {
                p.alpha = 255; p.shader = lin("#8FD3FF", "#3D7DFF", 0f, 8f, 0f, 55f)
                val d = Path().apply {
                    moveTo(32f, 8f); cubicTo(40f, 20f, 48f, 30f, 48f, 39f)
                    arcTo(RectF(16f, 23f, 48f, 55f), 0f, 180f); cubicTo(16f, 30f, 24f, 20f, 32f, 8f); close()
                }
                canvas.drawPath(d, p)
                s.shader = null; s.color = Color.argb(180, 255, 255, 255); s.strokeWidth = 3f
                canvas.drawArc(RectF(23f, 32f, 39f, 48f), 180f, -70f, false, s)
            }
            "lock", "unlock" -> {
                val open = name == "unlock"
                s.shader = null; s.color = c(if (open) "#FFC27A" else "#B9AEFF"); s.strokeWidth = 5f
                val sh = Path().apply {
                    moveTo(21f, 28f); lineTo(21f, 21f)
                    if (open) arcTo(RectF(21f, 8f, 43f, 30f), 180f, 140f) else arcTo(RectF(21f, 10f, 43f, 32f), 180f, 180f)
                    if (!open) lineTo(43f, 28f)
                }
                canvas.drawPath(sh, s)
                p.alpha = 255; p.shader = if (open) lin("#FFD28A", "#FF8A3D", 0f, 27f, 0f, 55f) else lin("#C9BFFF", "#7A68FF", 0f, 27f, 0f, 55f)
                canvas.drawRoundRect(RectF(14f, 27f, 50f, 55f), 8f, 8f, p)
                p.shader = null; p.color = Color.argb(150, 20, 10, 60)
                canvas.drawCircle(32f, 39f, 3.5f, p)
                canvas.drawRoundRect(RectF(30.5f, 40f, 33.5f, 47f), 1.5f, 1.5f, p)
            }
            "bulb" -> {
                p.color = Color.argb(46, 255, 200, 80); canvas.drawCircle(32f, 26f, 20f, p)
                p.alpha = 255; p.shader = RadialGradient(26f, 14f, 30f, c("#FFF3B0"), c("#FFB93D"), Shader.TileMode.CLAMP)
                val b = Path().apply { addCircle(32f, 24f, 16f, Path.Direction.CW) }
                b.op(poly(22f, 33f, 42f, 33f, 40f, 45f, 24f, 45f), Path.Op.UNION)
                canvas.drawPath(b, p)
                p.shader = null; p.color = c("#C9CED8"); canvas.drawRoundRect(RectF(24f, 47f, 40f, 51.5f), 2.25f, 2.25f, p)
                p.color = c("#9AA2B1"); canvas.drawRoundRect(RectF(26f, 53f, 38f, 57.5f), 2.25f, 2.25f, p)
            }
            "toggle" -> {
                p.alpha = 255; p.shader = lin("#7DF0B0", "#22B57A", 6f, 0f, 58f, 0f)
                canvas.drawRoundRect(RectF(6f, 20f, 58f, 46f), 13f, 13f, p)
                p.shader = null; p.color = c("#F5FFF9"); canvas.drawCircle(45f, 33f, 10f, p)
            }
            "bolt" -> {
                p.alpha = 255; p.shader = lin("#FFE57A", "#FFB21E", 0f, 6f, 0f, 58f)
                canvas.drawPath(poly(36f, 6f, 16f, 36f, 30f, 36f, 26f, 58f, 48f, 26f, 34f, 26f), p)
            }
            else -> { p.color = Color.argb(200, 200, 210, 225); canvas.drawCircle(32f, 32f, 8f, p) }
        }
        p.shader = null; s.shader = null
        canvas.restore()
    }

    private fun sun(cv: Canvas, cx: Float, cy: Float, r: Float) {
        p.alpha = 255; p.shader = RadialGradient(cx - .3f * r, cy - .4f * r, 1.6f * r, c("#FFE08A"), c("#FF9F2E"), Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, r, p)
        p.shader = null
        s.shader = null; s.color = c("#FFC24D"); s.strokeWidth = 3.5f
        for (i in 0 until 8) {
            val a = i * Math.PI / 4
            val r1 = r + 5; val r2 = r + 10
            cv.drawLine(cx + r1 * cos(a).toFloat(), cy + r1 * sin(a).toFloat(), cx + r2 * cos(a).toFloat(), cy + r2 * sin(a).toFloat(), s)
        }
    }

    private fun moon(cv: Canvas, cx: Float, cy: Float, r: Float) {
        val m = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        m.op(Path().apply { addCircle(cx + r * .55f, cy - r * .45f, r * .85f, Path.Direction.CW) }, Path.Op.DIFFERENCE)
        p.alpha = 255; p.shader = RadialGradient(cx - .3f * r, cy - .4f * r, 1.6f * r, c("#F1F3FF"), c("#9AA6FF"), Shader.TileMode.CLAMP)
        cv.drawPath(m, p)
        p.shader = null
    }

    private fun cloud(cv: Canvas, top: String, bottom: String, dx: Float, dy: Float, k: Float) {
        cv.save(); cv.translate(dx, dy); cv.scale(k, k)
        val path = Path().apply {
            addCircle(24f, 36f, 11f, Path.Direction.CW)
            addCircle(35f, 29f, 14f, Path.Direction.CW)
            addCircle(46f, 37f, 10f, Path.Direction.CW)
            addRoundRect(RectF(13f, 35f, 56f, 48f), 6.5f, 6.5f, Path.Direction.CW)
        }
        p.alpha = 255; p.shader = lin(top, bottom, 0f, 15f, 0f, 48f)
        cv.drawPath(path, p)
        p.shader = null
        cv.restore()
    }

    private fun poly(vararg xy: Float) = Path().apply {
        moveTo(xy[0], xy[1]); var i = 2
        while (i < xy.size) { lineTo(xy[i], xy[i + 1]); i += 2 }
        close()
    }
}
