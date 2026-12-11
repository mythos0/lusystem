package com.lusystem.game.match

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Drawable
import com.lusystem.game.game.Board
import com.lusystem.game.game.LegalMove
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.game.ShadowEngine
import kotlin.random.Random

/**
 * AI personas for online auto-match (feature 8): human-looking names with
 * procedurally generated avatar images. When there are not enough real
 * online players, matchmaking fills the remaining seats with personas; the
 * persona's brain runs on a real player's phone (assigned evenly), so the
 * opponent behaves exactly like the built-in AI but presents as human.
 */
object Personas {

    private val first = arrayOf(
        "Rahim", "Karim", "Tanvir", "Nusrat", "Sadia", "Priya", "Imran", "Rakib",
        "Mehedi", "Sumaiya", "Arif", "Jebin", "Fahim", "Tania", "Shohan", "Mim",
        "Raju", "Nasir", "Opu", "Lipi", "Alex", "Maria", "Daniel", "Sofia",
        "Aiden", "Chloe", "Omar", "Yuki", "Diego", "Aisha", "Rifat", "Sneha"
    )
    private val last = arrayOf(
        "Ahmed", "Hossain", "Islam", "Rahman", "Chowdhury", "Akter", "Begum", "Khan",
        "Sarker", "Molla", "Smith", "Johnson", "Garcia", "Kim", "Tanaka", "Silva"
    )

    private val palette = intArrayOf(
        0xFFE53935.toInt(), 0xFFD81B60.toInt(), 0xFF8E24AA.toInt(), 0xFF5E35B1.toInt(),
        0xFF3949AB.toInt(), 0xFF1E88E5.toInt(), 0xFF00897B.toInt(), 0xFF43A047.toInt(),
        0xFF7CB342.toInt(), 0xFFF4511E.toInt(), 0xFFFB8C00.toInt(), 0xFF6D4C41.toInt()
    )

    fun name(seed: Long): String {
        val r = Random(seed)
        return "${first[r.nextInt(first.size)]} ${last[r.nextInt(last.size)]}"
    }

    fun seedFor(name: String): Long = (name.hashCode().toLong() and 0x7FFFFFFFL)

    fun avatarColor(seed: Long): Int = palette[(seed % palette.size).toInt()]

    /** Generate `count` distinct persona names (never colliding with real players). */
    fun uniqueNames(count: Int, exclude: Set<String>): List<String> {
        val out = ArrayList<String>(count)
        var seed = System.currentTimeMillis()
        var guard = 0
        while (out.size < count && guard++ < 500) {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            val n = name(seed)
            if (n !in exclude && n !in out) out.add(n)
        }
        while (out.size < count) out.add("Player ${out.size + 1}")
        return out
    }

    fun avatar(name: String): PersonaAvatar = PersonaAvatar(name, seedFor(name))
}

/** Procedural avatar image: two-tone gradient circle + initial + accent dot. */
class PersonaAvatar(val label: String, val seed: Long) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 1f || h <= 1f) return
        val r = minOf(w, h) / 2f
        val cx = w / 2f
        val cy = h / 2f
        val base = Personas.avatarColor(seed)

        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            0f, 0f, w, h,
            lighten(base, 0.32f), darken(base, 0.28f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null

        // soft inner highlight
        paint.color = Color.argb(38, 255, 255, 255)
        canvas.drawCircle(cx - r * 0.3f, cy - r * 0.35f, r * 0.55f, paint)

        // initial
        val initial = label.trim().take(1).uppercase()
        paint.color = Color.WHITE
        paint.textSize = r * 1.02f
        paint.isFakeBoldText = true
        paint.textAlign = Paint.Align.CENTER
        val ty = cy - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(initial, cx, ty, paint)
        paint.textAlign = Paint.Align.LEFT
        paint.isFakeBoldText = false

        // accent dot
        paint.color = Color.argb(220, 255, 255, 255)
        canvas.drawCircle(cx + r * 0.62f, cy + r * 0.62f, r * 0.16f, paint)
    }

    private fun lighten(c: Int, f: Float): Int = mix(c, Color.WHITE, f)
    private fun darken(c: Int, f: Float): Int = mix(c, Color.BLACK, f)
    private fun mix(a: Int, b: Int, f: Float): Int {
        val ar = Color.red(a); val ag = Color.green(a); val ab = Color.blue(a)
        val br = Color.red(b); val bg = Color.green(b); val bb = Color.blue(b)
        return Color.rgb(
            (ar + (br - ar) * f).toInt().coerceIn(0, 255),
            (ag + (bg - ag) * f).toInt().coerceIn(0, 255),
            (ab + (bb - ab) * f).toInt().coerceIn(0, 255)
        )
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
}

/**
 * AI move chooser that runs against a [ShadowEngine] snapshot — used when a
 * phone controls an online persona seat: this phone receives the roll for the
 * persona, picks the move locally (same heuristics as the host AI) and
 * submits it, distributing the AI load evenly across players' phones.
 */
object AiPick {

    fun choose(shadow: ShadowEngine, level: Int): LegalMove {
        val moves = shadow.legal
        require(moves.isNotEmpty()) { "no legal moves to pick from" }
        if (moves.size == 1 || level <= 0) return moves[Random.nextInt(moves.size)]
        val p = shadow.turn
        val scored = moves.map { it to score(shadow, it, p, level) }
        if (level == 1) {
            val noisy = scored.map { it.first to it.second + Random.nextFloat() * 40f }
            return noisy.maxBy { it.second }.first
        }
        return scored.maxBy { it.second }.first
    }

    private fun score(s: ShadowEngine, m: LegalMove, p: Int, level: Int): Float {
        var v = 0f
        val from = m.from
        val to = m.to

        if (to == Board.HOME_STEP) v += 1000f
        if (from == -1 && to == 0) v += 120f

        // captures on landing
        val caps = capturesAt(s, p, to)
        if (caps.isNotEmpty()) {
            caps.forEach { c -> v += 420f + 6f * s.tokens[c.first][c.second].coerceAtLeast(0) }
        }

        // escaping danger
        if (from in 0..50 && !Board.isSafeStep(p, from) && threatAt(s, p, from) > 0) {
            v += 150f + 40f * (s.tokens[p][m.token].toFloat() / 56f)
        }

        // landing safety
        if (to in 0..50) {
            val safe = Board.isSafeStep(p, to)
            val stack = ownCountAt(s, p, to) >= 1
            if (safe) v += 60f
            if (stack) v += 70f
            if (!safe && !stack && level >= 2 && threatAt(s, p, to) > 0) v -= 170f
        }

        v += 1.6f * to
        if (to in 51..55) v += 80f
        return v
    }

    /** Opponent tokens captured if player [p] lands on [step]. */
    private fun capturesAt(s: ShadowEngine, p: Int, step: Int): List<Pair<Int, Int>> {
        if (step < 0 || step > 50) return emptyList()
        if (Board.isSafeStep(p, step)) return emptyList()
        val ti = Board.trackIndexOf(p, step)
        val res = ArrayList<Pair<Int, Int>>()
        for (spec in s.players) {
            val q = spec.seat
            if (q == p) continue
            var onCell = 0
            for (j in 0 until 4) {
                val st = s.tokens[q][j]
                if (st in 0..50 && Board.trackIndexOf(q, st) == ti) onCell++
            }
            for (j in 0 until 4) {
                val st = s.tokens[q][j]
                if (st in 0..50 && Board.trackIndexOf(q, st) == ti) {
                    if (s.rules.stackSafe && onCell >= 2) continue
                    res.add(q to j)
                }
            }
        }
        return res
    }

    private fun ownCountAt(s: ShadowEngine, p: Int, step: Int): Int {
        if (step < 0 || step > 50) return 0
        val ti = Board.trackIndexOf(p, step)
        var c = 0
        for (j in 0 until 4) {
            val st = s.tokens[p][j]
            if (st in 0..50 && Board.trackIndexOf(p, st) == ti) c++
        }
        return c
    }

    private fun threatAt(s: ShadowEngine, p: Int, step: Int): Int {
        if (step < 0 || step > 50) return 0
        val ti = Board.trackIndexOf(p, step)
        if (Board.safeTrack.contains(ti)) return 0
        var threat = 0
        for (spec in s.players) {
            val q = spec.seat
            if (q == p) continue
            for (j in 0 until 4) {
                val st = s.tokens[q][j]
                if (st in 0..50) {
                    val qTi = Board.trackIndexOf(q, st)
                    val dist = (ti - qTi + Board.TRACK_LEN) % Board.TRACK_LEN
                    if (dist in 1..6) threat++
                }
                if (st == -1 && Board.trackIndexOf(q, 0) == ti) threat++
            }
        }
        return threat
    }
}
