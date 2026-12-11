package com.lusystem.game.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import com.lusystem.game.game.Board
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.premium.ThemeManager
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Canvas Ludo board (15x15). Reads the live ThemeManager theme on every frame,
 * so premium board/token/dice/effect skins hot-apply mid-match without restart.
 */
class BoardView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var players: List<PlayerSpec> = emptyList()
    private var tokens: Array<IntArray> = Array(4) { IntArray(4) { -1 } }

    var turnSeat = -1
        set(v) { field = v; invalidate() }
    var legalTokens: Set<Int> = emptySet()
        set(v) { field = v; invalidate() }
    var interactiveSeat = -1

    var onTokenTap: ((seat: Int, token: Int) -> Unit)? = null

    // animation state
    private class Anim {
        var active = false
        var seat = 0
        var token = 0
        var path: IntArray = IntArray(0)
        var idx = 0
        var t0 = 0L
        val capturesAt = HashMap<Int, Int>() // pathIdx -> victimSeat for flash
        var onDone: (() -> Unit)? = null
    }

    private val anim = Anim()
    private val particles = ArrayList<Particle>()

    private class Particle(var x: Float, var y: Float, var vx: Float, var vy: Float,
                           var life: Float, var color: Int, var size: Float)

    private var pulsing = true
    private val choreographer = Choreographer.getInstance()
    private var choreographerRunning = false

    private val frameCallback = Choreographer.FrameCallback {
        choreographerRunning = false
        if (anim.active || particles.isNotEmpty()) {
            invalidate()
            scheduleFrame()
        }
    }

    private fun scheduleFrame() {
        if (!choreographerRunning) {
            choreographerRunning = true
            choreographer.postFrameCallback(frameCallback)
        }
    }

    private var cellSize = 0f
    private var boardLeft = 0f
    private var boardTop = 0f

    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val theme = ThemeManager.current
        val w = width.toFloat()
        val h = height.toFloat()
        val size = min(w, h)
        cellSize = size / 15f
        boardLeft = (w - size) / 2f
        boardTop = (h - size) / 2f

        // board background
        paintFill.color = theme.boardBg
        val r = cellSize * 0.45f
        rect.set(boardLeft + cellSize * 0.15f, boardTop + cellSize * 0.15f,
            boardLeft + size - cellSize * 0.15f, boardTop + size - cellSize * 0.15f)
        canvas.drawRoundRect(rect, r, r, paintFill)
        paintStroke.color = theme.boardBorder
        paintStroke.strokeWidth = cellSize * 0.12f
        canvas.drawRoundRect(rect, r, r, paintStroke)

        drawBases(canvas, theme)
        drawTrack(canvas, theme)
        drawHomeColumns(canvas, theme)
        drawCenter(canvas, theme)
        drawParticles(canvas)
        drawTokens(canvas, theme)
    }

    private fun cx(col: Float) = boardLeft + (col + 0.5f) * cellSize
    private fun cy(row: Float) = boardTop + (row + 0.5f) * cellSize

    private fun drawBases(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        val corners = arrayOf(
            0f to 0f, 9f to 0f, 9f to 9f, 0f to 9f
        )
        for (p in 0 until 4) {
            val (cc, rr) = corners[p]
            val color = playerColor(theme, p)
            // yard
            paintFill.color = lighten(color, 0.75f)
            rect.set(boardLeft + cc * cellSize + cellSize * 0.18f,
                boardTop + rr * cellSize + cellSize * 0.18f,
                boardLeft + (cc + 6) * cellSize - cellSize * 0.18f,
                boardTop + (rr + 6) * cellSize - cellSize * 0.18f)
            canvas.drawRoundRect(rect, cellSize * 0.5f, cellSize * 0.5f, paintFill)
            paintStroke.color = color
            paintStroke.strokeWidth = cellSize * 0.10f
            canvas.drawRoundRect(rect, cellSize * 0.5f, cellSize * 0.5f, paintStroke)
            // slots
            Board.baseSlots[p].forEach { (sc, sr) ->
                paintFill.color = Color.WHITE
                canvas.drawCircle(cx(sc), cy(sr), cellSize * 0.38f, paintFill)
                paintStroke.color = color
                paintStroke.strokeWidth = cellSize * 0.07f
                canvas.drawCircle(cx(sc), cy(sr), cellSize * 0.38f, paintStroke)
            }
        }
    }

    private fun drawTrack(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        for (i in 0 until Board.TRACK_LEN) {
            val (c, r) = Board.track[i]
            val ownerStart = Board.startIdx.indexOfFirst { it == i }
            val isSafe = i in Board.safeTrack
            val pad = cellSize * 0.06f
            rect.set(boardLeft + c * cellSize + pad, boardTop + r * cellSize + pad,
                boardLeft + (c + 1) * cellSize - pad, boardTop + (r + 1) * cellSize - pad)
            val rad = cellSize * 0.22f
            paintFill.color = when {
                ownerStart >= 0 -> lighten(playerColor(theme, ownerStart), 0.55f)
                isSafe -> theme.safeCell
                else -> theme.pathCell
            }
            canvas.drawRoundRect(rect, rad, rad, paintFill)
            paintStroke.color = theme.cellBorder
            paintStroke.strokeWidth = cellSize * 0.045f
            canvas.drawRoundRect(rect, rad, rad, paintStroke)
            if (isSafe && ownerStart < 0) {
                drawStar(canvas, cx(c.toFloat()), cy(r.toFloat()), cellSize * 0.30f, theme.homeGlow)
            }
        }
        // entry arrows for home columns
        val arrows = arrayOf(Pair(0 to 7, 0f), Pair(7 to 1, 90f), Pair(14 to 7, 180f), Pair(7 to 13, 270f))
        arrows.forEachIndexed { p, (cell, rot) ->
            val (c, r) = cell
            drawArrow(canvas, cx(c.toFloat()), cy(r.toFloat()), rot, playerColor(theme, p))
        }
    }

    private fun drawHomeColumns(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        for (p in 0 until 4) {
            val color = playerColor(theme, p)
            Board.homeColumns[p].forEach { (c, r) ->
                val pad = cellSize * 0.08f
                rect.set(boardLeft + c * cellSize + pad, boardTop + r * cellSize + pad,
                    boardLeft + (c + 1) * cellSize - pad, boardTop + (r + 1) * cellSize - pad)
                paintFill.color = lighten(color, 0.35f)
                canvas.drawRoundRect(rect, cellSize * 0.2f, cellSize * 0.2f, paintFill)
            }
        }
    }

    private fun drawCenter(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        val cx = boardLeft + 7.5f * cellSize
        val cy = boardTop + 7.5f * cellSize
        val half = 1.5f * cellSize
        val path = Path()
        val colors = intArrayOf(0, 1, 2, 3)
        val tips = arrayOf(
            floatArrayOf(cx, cy - half, cx - half, cy - half, cx - half, cy),        // top (red side)
            floatArrayOf(cx, cy - half, cx + half, cy - half, cx + half, cy),        // right (green)
            floatArrayOf(cx + half, cy, cx + half, cy + half, cx, cy + half),        // bottom (yellow)
            floatArrayOf(cx - half, cy, cx, cy + half, cx - half, cy + half)         // left (blue)
        )
        for (i in tips.indices) {
            path.reset()
            path.moveTo(tips[i][0], tips[i][1])
            path.lineTo(tips[i][2], tips[i][3])
            path.lineTo(tips[i][4], tips[i][5])
            path.close()
            paintFill.color = lighten(playerColor(theme, colors[i]), 0.15f)
            canvas.drawPath(path, paintFill)
            paintStroke.color = Color.WHITE
            paintStroke.strokeWidth = cellSize * 0.05f
            canvas.drawPath(path, paintStroke)
        }
        paintFill.color = Color.WHITE
        canvas.drawCircle(cx, cy, cellSize * 0.55f, paintFill)
        paintText.color = theme.boardBg
        paintText.textSize = cellSize * 0.5f
        // finished counters
        for (p in 0 until 4) {
            val n = tokens[p].count { it == Board.HOME_STEP }
            if (n > 0) {
                paintText.color = playerColor(theme, p)
                paintText.textSize = cellSize * 0.42f
                val (tc, tr) = when (p) {
                    0 -> 6.7f to 6.7f; 1 -> 8.3f to 6.7f; 2 -> 8.3f to 8.3f; else -> 6.7f to 8.3f
                }
                canvas.drawText("$n", cx(tc), cy(tr) + cellSize * 0.15f, paintText)
            }
        }
    }

    // ------------------------------------------------------------------
    // Tokens
    // ------------------------------------------------------------------

    fun updateTokens(t: Array<IntArray>) {
        for (p in 0 until 4) for (i in 0 until 4) tokens[p][i] = t[p][i]
        if (!anim.active) invalidate()
    }

    /** Animate a token stepping through [pathSteps]; calls onDone at the end. */
    fun animateMove(seat: Int, tokenIdx: Int, pathSteps: IntArray, onDone: (() -> Unit)? = null) {
        if (pathSteps.isEmpty()) { onDone?.invoke(); return }
        anim.active = true
        anim.seat = seat
        anim.token = tokenIdx
        anim.path = pathSteps
        anim.idx = 0
        anim.t0 = System.nanoTime()
        anim.onDone = onDone
        scheduleFrame()
    }

    fun celebrate(seat: Int) {
        val color = playerColor(ThemeManager.current, seat)
        for (i in 0 until 80) {
            val angle = Math.random() * Math.PI * 2
            val speed = (0.02 + Math.random() * 0.08).toFloat() * cellSize
            particles.add(Particle(
                boardLeft + 7.5f * cellSize, boardTop + 7.5f * cellSize,
                (Math.cos(angle) * speed).toFloat(), (Math.sin(angle) * speed).toFloat() - 0.05f * cellSize,
                1.0f, if (i % 3 == 0) color else Color.WHITE, cellSize * (0.08f + (Math.random() * 0.12).toFloat())
            ))
        }
        scheduleFrame()
    }

    private fun tokenCellCenter(seat: Int, tokenIdx: Int): Pair<Float, Float> {
        val step = tokens[seat][tokenIdx]
        return when {
            step == -1 -> {
                val (c, r) = Board.baseSlots[seat][tokenIdx]
                cx(c) to cy(r)
            }
            step < Board.HOME_STEP -> {
                val (c, r) = Board.cellFor(seat, step)
                cx(c.toFloat()) to cy(r.toFloat())
            }
            else -> {
                // parked in center triangle corner
                val (dc, dr) = when (seat) {
                    0 -> 6.95f to 6.95f; 1 -> 8.05f to 6.95f; 2 -> 8.05f to 8.05f; else -> 6.95f to 8.05f
                }
                cx(dc) + ((tokenIdx % 2) - 0.5f) * cellSize * 0.3f to
                    cy(dr) + ((tokenIdx / 2) - 0.5f) * cellSize * 0.3f
            }
        }
    }

    /** Stacked tokens on the same ring cell get a slight offset so all are visible. */
    private fun stackOffset(seat: Int, tokenIdx: Int): Pair<Float, Float> {
        val step = tokens[seat][tokenIdx]
        if (step < 0 || step > 50) return 0f to 0f
        val same = ArrayList<Pair<Int, Int>>()
        for (p in 0 until 4) for (i in 0 until 4) {
            val s = tokens[p][i]
            if (s in 0..50 && Board.trackIndexOf(p, s) == Board.trackIndexOf(seat, step)) same.add(p to i)
        }
        val idx = same.indexOf(seat to tokenIdx)
        if (idx <= 0) return 0f to 0f
        val ang = (idx * Math.PI / 3.0).toFloat()
        return (Math.cos(ang) * cellSize * 0.16).toFloat() to (Math.sin(ang) * cellSize * 0.16).toFloat()
    }

    private fun drawTokens(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        val now = System.nanoTime()
        val stepMs = 135L
        val animPos: Pair<Float, Float>? = if (anim.active) {
            val total = anim.path.size
            val elapsed = (now - anim.t0) / 1_000_000
            val done = elapsed / stepMs
            if (done >= total) {
                // finish animation
                tokens[anim.seat][anim.token] = anim.path.last()
                anim.active = false
                val cb = anim.onDone
                anim.onDone = null
                cb?.invoke()
                invalidate()
                null
            } else {
                anim.idx = done.toInt()
                val fromStep = if (anim.idx == 0) (anim.path[0] - 1).coerceAtLeast(0) else anim.path[anim.idx - 1]
                val toStep = anim.path[anim.idx]
                val frac = done - anim.idx
                val (fc, fr) = if (anim.path[0] == 0 && anim.idx == 0) Board.baseSlots[anim.seat][anim.token].let { (a, b) -> a.toFloat() to b.toFloat() }
                else Board.cellFor(anim.seat, fromStep).let { (a, b) -> a.toFloat() to b.toFloat() }
                val (tc, tr) = Board.cellFor(anim.seat, toStep).let { (a, b) -> a.toFloat() to b.toFloat() }
                (cx(fc) + (cx(tc) - cx(fc)) * frac) to (cy(fr) + (cy(tr) - cy(fr)) * frac)
            }
        } else null

        for (p in 0 until 4) {
            if (players.none { it.seat == p } ) continue
            val color = if (theme.tokenColors != null) theme.tokenColors[p] else theme.playerColors[p]
            for (i in 0 until 4) {
                var (x, y) = tokenCellCenter(p, i)
                val (ox, oy) = stackOffset(p, i)
                x += ox; y += oy
                if (anim.active && anim.seat == p && anim.token == i && animPos != null) {
                    x = animPos.first; y = animPos.second
                }
                val isLegal = p == interactiveSeat && i in legalTokens
                val isTurn = p == turnSeat
                val radius = cellSize * 0.36f * (if (isLegal) 1.08f else 1f)
                // glow for legal tokens (pulsing)
                if (isLegal) {
                    val pulse = 0.5f + 0.5f * kotlin.math.sin(now / 160_000_000.0 * Math.PI * 2).toFloat()
                    paintFill.color = lighten(color, 0.35f + 0.35f * pulse)
                    paintFill.alpha = (90 + 110 * pulse).toInt()
                    canvas.drawCircle(x, y, radius * (1.35f + 0.15f * pulse), paintFill)
                    paintFill.alpha = 255
                }
                drawTokenShape(canvas, x, y, radius, color, theme, isTurn)
            }
        }
    }

    private fun drawTokenShape(canvas: Canvas, x: Float, y: Float, r: Float, color: Int,
                               theme: com.lusystem.game.premium.ThemeSpec, isTurn: Boolean) {
        when (theme.tokenShape) {
            "hex" -> {
                val path = Path()
                for (i in 0 until 6) {
                    val a = Math.PI / 6 + i * Math.PI / 3
                    val px = (x + r * Math.cos(a)).toFloat()
                    val py = (y + r * Math.sin(a)).toFloat()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
                paintFill.color = color
                canvas.drawPath(path, paintFill)
                paintStroke.color = darken(color, 0.4f)
                paintStroke.strokeWidth = r * 0.16f
                canvas.drawPath(path, paintStroke)
            }
            "star" -> {
                drawStar(canvas, x, y, r * 1.15f, color)
                paintStroke.color = darken(color, 0.4f)
                paintStroke.strokeWidth = r * 0.12f
            }
            else -> {
                if (theme.tokenGlow) {
                    paintFill.color = lighten(color, 0.5f)
                    paintFill.alpha = 90
                    canvas.drawCircle(x, y, r * 1.45f, paintFill)
                    paintFill.alpha = 255
                }
                paintFill.color = color
                canvas.drawCircle(x, y, r, paintFill)
                paintStroke.color = darken(color, 0.45f)
                paintStroke.strokeWidth = r * 0.15f
                canvas.drawCircle(x, y, r, paintStroke)
                paintFill.color = Color.WHITE
                canvas.drawCircle(x - r * 0.28f, y - r * 0.30f, r * 0.24f, paintFill)
            }
        }
        if (isTurn) {
            paintStroke.color = Color.WHITE
            paintStroke.strokeWidth = r * 0.10f
            canvas.drawCircle(x, y, r * 1.18f, paintStroke)
        }
    }

    private fun drawParticles(canvas: Canvas) {
        val iter = particles.iterator()
        while (iter.hasNext()) {
            val p = iter.next()
            p.x += p.vx; p.y += p.vy
            p.vy += cellSize * 0.004f
            p.life -= 0.016f
            if (p.life <= 0) { iter.remove(); continue }
            paintFill.color = p.color
            paintFill.alpha = (255 * p.life.coerceIn(0f, 1f)).toInt()
            canvas.drawCircle(p.x, p.y, p.size * p.life, paintFill)
        }
        paintFill.alpha = 255
    }

    private fun drawStar(canvas: Canvas, x: Float, y: Float, r: Float, color: Int) {
        val path = Path()
        for (i in 0 until 10) {
            val rad = if (i % 2 == 0) r else r * 0.45f
            val a = -Math.PI / 2 + i * Math.PI / 5
            val px = (x + rad * Math.cos(a)).toFloat()
            val py = (y + rad * Math.sin(a)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        paintFill.color = color
        canvas.drawPath(path, paintFill)
    }

    private fun drawArrow(canvas: Canvas, x: Float, y: Float, rotDeg: Float, color: Int) {
        canvas.save()
        canvas.rotate(rotDeg, x, y)
        val path = Path()
        val s = cellSize * 0.3f
        path.moveTo(x, y - s)
        path.lineTo(x - s * 0.8f, y + s * 0.5f)
        path.lineTo(x + s * 0.8f, y + s * 0.5f)
        path.close()
        paintFill.color = color
        paintFill.alpha = 200
        canvas.drawPath(path, paintFill)
        paintFill.alpha = 255
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_DOWN) return true
        val x = event.x
        val y = event.y
        var best = -1
        var bestD = Float.MAX_VALUE
        if (interactiveSeat in 0..3) {
            for (i in 0 until 4) {
                if (i !in legalTokens) continue
                val (tx, ty) = tokenCellCenter(interactiveSeat, i)
                val d = (tx - x) * (tx - x) + (ty - y) * (ty - y)
                if (d < bestD) { bestD = d; best = i }
            }
        }
        if (best >= 0 && bestD < (cellSize * 1.1f) * (cellSize * 1.1f)) {
            onTokenTap?.invoke(interactiveSeat, best)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun playerColor(theme: com.lusystem.game.premium.ThemeSpec, seat: Int): Int = theme.playerColors[seat]

    private fun lighten(c: Int, f: Float): Int {
        val r = Color.red(c) + (255 - Color.red(c)) * f
        val g = Color.green(c) + (255 - Color.green(c)) * f
        val b = Color.blue(c) + (255 - Color.blue(c)) * f
        return Color.rgb(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
    }

    private fun darken(c: Int, f: Float): Int {
        val r = Color.red(c) * (1 - f)
        val g = Color.green(c) * (1 - f)
        val b = Color.blue(c) * (1 - f)
        return Color.rgb(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
    }
}

/** Simple dice face view with a short roll animation. */
class DiceView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var value = 6
        set(v) { field = v; invalidate() }
    var faceColor: Int = Color.rgb(252, 252, 255)
    var pipColor: Int = Color.rgb(30, 32, 40)
    var borderColor: Int = Color.rgb(120, 126, 150)
    var spinning = false
        private set

    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rand = java.util.Random()

    private val spinner = object : Runnable {
        override fun run() {
            if (spinning) {
                value = rand.nextInt(6) + 1
                postDelayed(this, 70)
            }
        }
    }

    fun spin(finalValue: Int, onSettled: (() -> Unit)? = null) {
        spinning = true
        post(spin)
        postDelayed({
            spinning = false
            value = finalValue
            invalidate()
            onSettled?.invoke()
        }, 650)
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        val pad = s * 0.06f
        val rect = RectF(pad, pad, s - pad, s - pad)
        paintFill.color = faceColor
        canvas.drawRoundRect(rect, s * 0.18f, s * 0.18f, paintFill)
        paintStroke.color = borderColor
        paintStroke.strokeWidth = s * 0.05f
        canvas.drawRoundRect(rect, s * 0.18f, s * 0.18f, paintStroke)

        val cx = s / 2
        val cy = s / 2
        val o = s * 0.22f
        paintFill.color = pipColor
        val r = s * 0.075f
        when (value) {
            1 -> canvas.drawCircle(cx, cy, r * 1.2f, paintFill)
            2 -> { canvas.drawCircle(cx - o, cy - o, r, paintFill); canvas.drawCircle(cx + o, cy + o, r, paintFill) }
            3 -> { canvas.drawCircle(cx - o, cy - o, r, paintFill); canvas.drawCircle(cx, cy, r, paintFill); canvas.drawCircle(cx + o, cy + o, r, paintFill) }
            4 -> { canvas.drawCircle(cx - o, cy - o, r, paintFill); canvas.drawCircle(cx + o, cy - o, r, paintFill); canvas.drawCircle(cx - o, cy + o, r, paintFill); canvas.drawCircle(cx + o, cy + o, r, paintFill) }
            5 -> { canvas.drawCircle(cx - o, cy - o, r, paintFill); canvas.drawCircle(cx + o, cy - o, r, paintFill); canvas.drawCircle(cx, cy, r, paintFill); canvas.drawCircle(cx - o, cy + o, r, paintFill); canvas.drawCircle(cx + o, cy + o, r, paintFill) }
            6 -> { canvas.drawCircle(cx - o, cy - o, r, paintFill); canvas.drawCircle(cx + o, cy - o, r, paintFill); canvas.drawCircle(cx - o, cy, r, paintFill); canvas.drawCircle(cx + o, cy, r, paintFill); canvas.drawCircle(cx - o, cy + o, r, paintFill); canvas.drawCircle(cx + o, cy + o, r, paintFill) }
        }
    }
}
