package com.lusystem.game.coins

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.View
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Lusy elixir — a hand-drawn animated potion bottle that represents the
 * Lusy coin: golden liquid with a living wavy surface, rising bubbles, a
 * pulsing glow, twinkling sparkles and a shine sweeping across the glass.
 *
 * Use [ElixirView] for live animated displays and [ElixirDrawable] for static
 * list icons. Both share [ElixirArt] so they look identical.
 */
class ElixirView(context: Context) : View(context) {

    /** 0..1 how full the flask is (animates on balance change). */
    var level: Float = 0.62f
        set(v) { field = v.coerceIn(0.15f, 0.92f); invalidate() }

    /** Extra sparkle burst, e.g. when coins are received. */
    fun celebrate() {
        celebrateUntil = System.currentTimeMillis() + 2200
    }

    @Volatile private var celebrateUntil = 0L
    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3200
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { a ->
            phase = a.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val celebrating = System.currentTimeMillis() < celebrateUntil
        ElixirArt.draw(canvas, width.toFloat(), height.toFloat(), phase, level, celebrating)
    }
}

/** Static icon variant for lists and buttons. */
class ElixirDrawable(private val staticLevel: Float = 0.62f) : Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        ElixirArt.draw(canvas, bounds.width().toFloat(), bounds.height().toFloat(), 0.33f, staticLevel, false, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
}

/** Shared drawing routine (unit-square layout scaled to the view). */
object ElixirArt {

    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()

    private const val GOLD_TOP = 0xFFFCE38A.toInt()
    private const val GOLD_MID = 0xFFFFB300.toInt()
    private const val GOLD_BOT = 0xFFE65100.toInt()
    private const val GLASS = 0x66FFFFFF
    private const val GLASS_EDGE = -0x4C000001 // 0xB3FFFFFF as signed Int (66% white)

    fun draw(canvas: Canvas, w: Float, h: Float, t: Float, level: Float, celebrating: Boolean, reuse: android.graphics.Paint? = null) {
        if (w <= 4f || h <= 4f) return
        val paint = reuse ?: p
        val s = min(w, h)
        val cx = w / 2f
        val top = h * 0.5f - s * 0.46f

        // ---- flask geometry ----
        val corkTop = top
        val corkH = s * 0.085f
        val corkW = s * 0.24f
        val neckTop = corkTop + corkH
        val neckH = s * 0.14f
        val neckW = s * 0.13f
        val bulbR = s * 0.335f
        val bulbCy = neckTop + neckH + bulbR * 0.92f
        val bulbCx = cx
        val bulbBottom = bulbCy + bulbR

        // ---- 1) pulsing golden halo ----
        val glowA = 46f + 34f * sin(t * 2f * Math.PI.toFloat()).coerceAtLeast(0f) + if (celebrating) 60f else 0f
        paint.style = android.graphics.Paint.Style.FILL
        paint.shader = android.graphics.RadialGradient(
            bulbCx, bulbCy, bulbR * 1.65f,
            intArrayOf(Color.argb(glowA.toInt(), 255, 193, 7), Color.argb(0, 255, 193, 7)),
            null, android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawCircle(bulbCx, bulbCy, bulbR * 1.65f, paint)
        paint.shader = null

        // ---- 2) liquid inside the bulb (clipped) ----
        canvas.save()
        path.reset()
        path.addCircle(bulbCx, bulbCy, bulbR * 0.97f, android.graphics.Path.Direction.CW)
        canvas.clipPath(path)

        val liquidTop = bulbBottom - (2f * bulbR * 0.97f) * level
        paint.shader = android.graphics.LinearGradient(
            bulbCx, liquidTop, bulbCx, bulbBottom,
            intArrayOf(GOLD_TOP, GOLD_MID, GOLD_BOT),
            floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        path.reset()
        path.moveTo(bulbCx - bulbR, liquidTop)
        val step = bulbR / 14f
        var x = bulbCx - bulbR + step
        while (x <= bulbCx + bulbR + step) {
            val wave = sin(x / bulbR * 3.6f + t * 2f * Math.PI.toFloat()) * (s * 0.018f) +
                sin(x / bulbR * 7.2f - t * 2f * Math.PI.toFloat() * 1.7f) * (s * 0.009f)
            path.lineTo(x, liquidTop + wave)
            x += step
        }
        path.lineTo(bulbCx + bulbR, bulbBottom + bulbR)
        path.lineTo(bulbCx - bulbR, bulbBottom + bulbR)
        path.close()
        canvas.drawPath(path, paint)
        paint.shader = null

        // ---- 3) bubbles rising ----
        for (i in 0 until 6) {
            val speed = 0.10f + (i % 3) * 0.055f
            val prog = (t * speed + i * 0.163f) % 1f
            val bx = bulbCx + sin(t * 2f * Math.PI.toFloat() * (0.6f + i * 0.13f) + i * 2.1f) * bulbR * 0.55f
            val by = bulbBottom - prog * (bulbBottom - liquidTop) * 0.96f
            val br = s * (0.010f + (i % 3) * 0.005f) * (1f - prog * 0.4f)
            val a = (200 * (1f - prog * 0.75f)).toInt().coerceIn(0, 255)
            paint.color = Color.argb(a, 255, 236, 179)
            canvas.drawCircle(bx, by, br, paint)
        }

        // meniscus highlight
        paint.color = Color.argb(120, 255, 248, 225)
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = s * 0.012f
        canvas.drawLine(bulbCx - bulbR * 0.8f, liquidTop + s * 0.012f, bulbCx + bulbR * 0.8f, liquidTop + s * 0.012f, paint)
        canvas.restore()
        paint.style = android.graphics.Paint.Style.FILL

        // ---- 4) glass: neck + bulb outline ----
        paint.color = GLASS
        canvas.drawRect(bulbCx - neckW / 2f, neckTop, bulbCx + neckW / 2f, neckTop + neckH + bulbR * 0.2f, paint)
        paint.color = GLASS_EDGE
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = max(1.6f, s * 0.016f)
        canvas.drawCircle(bulbCx, bulbCy, bulbR, paint)
        canvas.drawRect(
            bulbCx - neckW / 2f, neckTop, bulbCx + neckW / 2f, neckTop + neckH,
            paint
        )

        // ---- 5) cork ----
        paint.style = android.graphics.Paint.Style.FILL
        paint.shader = android.graphics.LinearGradient(
            bulbCx - corkW / 2f, corkTop, bulbCx + corkW / 2f, corkTop + corkH,
            0xFFA97548.toInt(), 0xFF7A4E28.toInt(), android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            android.graphics.RectF(bulbCx - corkW / 2f, corkTop, bulbCx + corkW / 2f, corkTop + corkH),
            s * 0.02f, s * 0.02f, paint
        )
        paint.shader = null

        // ---- 6) shine sweep on the glass ----
        val sweep = (t * 360f) % 360f
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeCap = android.graphics.Paint.Cap.ROUND
        paint.strokeWidth = s * 0.030f
        paint.color = Color.argb(110, 255, 255, 255)
        canvas.drawArc(
            android.graphics.RectF(bulbCx - bulbR * 0.76f, bulbCy - bulbR * 0.76f, bulbCx + bulbR * 0.76f, bulbCy + bulbR * 0.76f),
            sweep, 46f, false, paint
        )
        paint.strokeCap = android.graphics.Paint.Cap.BUTT

        // ---- 7) twinkling sparkles ----
        val spark = floatArrayOf(0.18f, 0.44f, 0.66f, 0.86f)
        for (i in spark.indices) {
            val sw = abs(sin(t * 2f * Math.PI.toFloat() * (0.8f + i * 0.21f) + i * 1.9f))
            if (sw < 0.12f) continue
            val sx = bulbCx + bulbR * (spark[i] - 0.5f) * 1.5f
            val sy = bulbCy - bulbR * 0.55f + (i % 2) * bulbR * 0.75f
            drawStar(canvas, paint, sx, sy, s * 0.035f * sw * (if (celebrating) 1.7f else 1f), Color.argb((235 * sw).toInt(), 255, 244, 214))
        }
        if (celebrating) {
            for (i in 0 until 8) {
                val prog = (t * 0.8f + i * 0.125f) % 1f
                val sx = bulbCx + sin(i * 2.4f) * bulbR * (0.4f + prog * 1.1f)
                val sy = bulbBottom - prog * bulbR * 2.4f
                drawStar(canvas, paint, sx, sy, s * 0.028f * (1f - prog), Color.argb((220 * (1f - prog)).toInt(), 255, 224, 130))
            }
        }
        paint.style = android.graphics.Paint.Style.FILL
    }

    private fun drawStar(canvas: Canvas, paint: android.graphics.Paint, x: Float, y: Float, r: Float, color: Int) {
        if (r <= 0.3f) return
        paint.color = color
        paint.style = android.graphics.Paint.Style.FILL
        path.reset()
        path.moveTo(x, y - r)
        path.quadTo(x + r * 0.18f, y - r * 0.18f, x + r, y)
        path.quadTo(x + r * 0.18f, y + r * 0.18f, x, y + r)
        path.quadTo(x - r * 0.18f, y + r * 0.18f, x - r, y)
        path.quadTo(x - r * 0.18f, y - r * 0.18f, x, y - r)
        path.close()
        canvas.drawPath(path, paint)
    }
}
