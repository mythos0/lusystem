package com.lusystem.game.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import com.lusystem.game.game.Board
import com.lusystem.game.game.Capture
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.premium.ThemeManager
import kotlin.math.min
import kotlin.math.sin

/**
 * 3D-look Canvas Ludo board (15x15).
 *
 * Rendering follows docs/research/BOARD_DESIGN.md:
 * a lacquered gold-riveted frame with a recessed ivory play well, embossed
 * tiles for cells, drilled-recess yard slots, candy-dome tokens with contact
 * shadows and speculars, glossy concave-pip dice, and eased hop animations
 * with capture flash + fly-home victim flights.
 *
 * Reads the live ThemeManager theme on every frame, so premium
 * board/token/dice/effect skins hot-apply mid-match without restart.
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

    // ------------------------------------------------------------------
    // Animation state
    // ------------------------------------------------------------------

    /** A token being sent home by a capture. */
    private class Victim(
        val seat: Int, val token: Int,
        val fromX: Float, val fromY: Float,
        val toX: Float, val toY: Float,
        val color: Int
    )

    private class Anim {
        var phase = 0            // 0 idle, 1 mover hopping, 2 victims flying
        var seat = 0
        var token = 0
        var path: IntArray = IntArray(0)
        var t0 = 0L
        var stepMs = 135L
        var flightMs = 380L
        var victims: List<Victim> = emptyList()
        var flashed = false
        var onDone: (() -> Unit)? = null
        val totalMoveMs: Long get() = path.size * stepMs
    }

    private val anim = Anim()
    private val particles = ArrayList<Particle>()

    private sealed class Particle {
        class Spark(var x: Float, var y: Float, var vx: Float, var vy: Float,
                    var life: Float, var color: Int, var size: Float) : Particle()
        class Ring(var x: Float, var y: Float, var r: Float, var vr: Float,
                   var life: Float, var color: Int) : Particle()
    }

    private var choreographerRunning = false
    private val choreographer = Choreographer.getInstance()
    private val frameCallback = Choreographer.FrameCallback {
        choreographerRunning = false
        if (anim.phase != 0 || particles.isNotEmpty()) {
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

    // layout metrics
    private var cellSize = 0f
    private var boardLeft = 0f
    private var boardTop = 0f

    // reusable paints (allocated once)
    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val rect2 = RectF()

    // theme-independent premium constants
    private companion object {
        val FRAME_TOP = Color.rgb(62, 49, 32)      // lacquered top edge
        val FRAME_BOT = Color.rgb(31, 24, 16)      // lacquered bottom edge
        val GOLD = Color.rgb(201, 162, 39)         // #C9A227
        val GOLD_HI = Color.rgb(255, 224, 131)     // #FFE083
        val GOLD_LO = Color.rgb(138, 107, 27)      // #8A6B1B
        val WELL_TOP = Color.rgb(247, 242, 230)    // ivory well top
        val WELL_BOT = Color.rgb(235, 226, 207)    // ivory well bottom
        val TILE_LIGHT = 0.07f                    // tile gradient lightness
        val TILE_DARK = 0.09f
    }

    override fun onDraw(canvas: Canvas) {
        val theme = ThemeManager.current
        val w = width.toFloat()
        val h = height.toFloat()
        // keep a breathing margin so the gold frame never touches the screen edge
        val size = min(w, h) * 0.95f
        cellSize = size / 15f
        boardLeft = (w - size) / 2f
        boardTop = (h - size) / 2f

        drawFrame(canvas)
        drawYards(canvas, theme)
        drawTrack(canvas, theme)
        drawHomeColumns(canvas, theme)
        drawCenter(canvas, theme)
        drawParticles(canvas)
        drawTokens(canvas, theme)
    }

    private fun cx(col: Float) = boardLeft + (col + 0.5f) * cellSize
    private fun cy(row: Float) = boardTop + (row + 0.5f) * cellSize

    // ------------------------------------------------------------------
    // 3D helpers
    // ------------------------------------------------------------------

    private fun vGrad(canvas: Canvas, r: RectF, top: Int, bottom: Int, paint: Paint): LinearGradient {
        paint.alpha = 255 // never inherit a stale alpha from shadow passes
        val g = LinearGradient(r.left, r.top, r.left, r.bottom, top, bottom, Shader.TileMode.CLAMP)
        paint.shader = g
        canvas.drawRoundRect(r, r.width() * 0.22f, r.width() * 0.22f, paint)
        paint.shader = null
        return g
    }

    /** Raised-tile bevel: light top/left edge, dark bottom/right edge. */
    private fun emboss(canvas: Canvas, r: RectF, radius: Float) {
        // top/left light bevel
        paintStroke.strokeWidth = r.width() * 0.05f
        paintStroke.color = Color.argb(185, 255, 255, 255)
        canvas.drawLine(r.left + radius * 0.4f, r.top + 1.2f, r.right - radius * 0.4f, r.top + 1.2f, paintStroke)
        canvas.drawLine(r.left + 1.2f, r.top + radius * 0.4f, r.left + 1.2f, r.bottom - radius * 0.4f, paintStroke)
        // bottom/right dark bevel
        paintStroke.strokeWidth = r.width() * 0.05f
        paintStroke.color = Color.argb(74, 0, 0, 0)
        canvas.drawLine(r.left + radius * 0.4f, r.bottom - 1.2f, r.right - radius * 0.4f, r.bottom - 1.2f, paintStroke)
        canvas.drawLine(r.right - 1.2f, r.top + radius * 0.4f, r.right - 1.2f, r.bottom - radius * 0.4f, paintStroke)
    }

    /** Full 3D tile: offset drop shadow + vertical gradient + bevel + border. */
    private fun tile3d(canvas: Canvas, r: RectF, radius: Float, top: Int, bottom: Int, border: Int) {
        // filled offset drop shadow (reads as tile floating on the well)
        val e = r.width() * 0.045f
        paintFill.color = Color.argb(52, 0, 0, 0)
        rect2.set(r.left + e, r.top + e, r.right + e, r.bottom + e)
        canvas.drawRoundRect(rect2, radius, radius, paintFill)
        // vertical gradient body (opaque: reset the paint alpha the shadow left behind)
        paintFill.alpha = 255
        paintFill.shader = LinearGradient(r.left, r.top, r.left, r.bottom, top, bottom, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(r, radius, radius, paintFill)
        paintFill.shader = null
        emboss(canvas, r, radius)
        paintStroke.strokeWidth = r.width() * 0.055f
        paintStroke.color = border
        canvas.drawRoundRect(r, radius, radius, paintStroke)
    }

    /** Soft layered shadow (renderer-safe: no MaskFilter). */
    private fun softShadow(canvas: Canvas, r: RectF, radius: Float, off: Float) {
        paintFill.color = Color.argb(30, 0, 0, 0)
        rect2.set(r.left + off, r.top + off, r.right + off, r.bottom + off)
        canvas.drawRoundRect(rect2, radius, radius, paintFill)
        paintFill.color = Color.argb(22, 0, 0, 0)
        rect2.set(r.left + off * 1.6f, r.top + off * 1.6f, r.right + off * 1.6f, r.bottom + off * 1.6f)
        canvas.drawRoundRect(rect2, radius, radius, paintFill)
        paintFill.color = Color.argb(14, 0, 0, 0)
        rect2.set(r.left + off * 2.2f, r.top + off * 2.2f, r.right + off * 2.2f, r.bottom + off * 2.2f)
        canvas.drawRoundRect(rect2, radius, radius, paintFill)
    }

    // ------------------------------------------------------------------
    // Frame + backdrop
    // ------------------------------------------------------------------

    private fun drawFrame(canvas: Canvas) {
        val size = 15f * cellSize
        val fw = cellSize * 0.34f // frame width
        val rad = cellSize * 0.45f

        // ambient board shadow
        rect.set(boardLeft, boardTop, boardLeft + size, boardTop + size)
        softShadow(canvas, rect, rad, cellSize * 0.10f)

        // lacquered frame (vertical top-lit gradient)
        rect.set(boardLeft, boardTop, boardLeft + size, boardTop + size)
        vGrad(canvas, rect, FRAME_TOP, FRAME_BOT, paintFill)

        // gold hairline: outer top edge + inner seam
        paintStroke.strokeWidth = cellSize * 0.045f
        paintStroke.color = Color.argb(160, 201, 162, 39)
        canvas.drawRoundRect(
            RectF(boardLeft + 1f, boardTop + 1f, boardLeft + size - 1f, boardTop + size - 1f), rad, rad, paintStroke)
        rect.set(boardLeft + fw, boardTop + fw, boardLeft + size - fw, boardTop + size - fw)
        paintStroke.color = Color.argb(130, 138, 107, 27)
        canvas.drawRoundRect(rect, rad * 0.7f, rad * 0.7f, paintStroke)

        // ivory play well (recessed: top inner shadow)
        vGrad(canvas, rect, WELL_TOP, WELL_BOT, paintFill)
        paintFill.color = Color.argb(50, 0, 0, 0)
        rect2.set(rect.left, rect.top, rect.right, rect.top + cellSize * 0.07f)
        canvas.drawRect(rect2, paintFill)

        // gold rivets on frame corners
        val inset = fw * 0.5f
        val rv = cellSize * 0.13f
        val positions = arrayOf(
            boardLeft + inset to boardTop + inset,
            boardLeft + size - inset to boardTop + inset,
            boardLeft + inset to boardTop + size - inset,
            boardLeft + size - inset to boardTop + size - inset
        )
        for ((px, py) in positions) {
            paintFill.alpha = 255
            paintFill.shader = RadialGradient(
                px - rv * 0.35f, py - rv * 0.35f, rv * 1.4f,
                GOLD_HI, GOLD_LO, Shader.TileMode.CLAMP)
            canvas.drawCircle(px, py, rv, paintFill)
            paintFill.shader = null
            paintStroke.strokeWidth = rv * 0.22f
            paintStroke.color = Color.argb(90, 0, 0, 0)
            canvas.drawCircle(px, py, rv, paintStroke)
            paintFill.color = Color.argb(220, 255, 255, 255)
            canvas.drawCircle(px - rv * 0.32f, py - rv * 0.36f, rv * 0.18f, paintFill)
        }
    }

    // ------------------------------------------------------------------
    // Yards
    // ------------------------------------------------------------------

    private fun yardRect(p: Int): RectF {
        val corners = arrayOf(
            0f to 0f, 9f to 0f, 9f to 9f, 0f to 9f
        )
        val (cc, rr) = corners[p]
        val m = cellSize * 0.28f
        return RectF(
            boardLeft + cc * cellSize + m,
            boardTop + rr * cellSize + m,
            boardLeft + (cc + 6) * cellSize - m,
            boardTop + (rr + 6) * cellSize - m)
    }

    private fun drawYards(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        for (p in 0 until 4) {
            val color = playerColor(theme, p)
            val active = p == turnSeat
            val r = yardRect(p)
            val rad = cellSize * 0.35f

            // turn aura behind the active yard
            if (active) {
                val now = System.nanoTime()
                val breathe = 0.5f + 0.5f * sin(now / 400_000_000.0 * Math.PI * 2).toFloat()
                paintFill.alpha = 255
                paintFill.shader = RadialGradient(
                    r.centerX(), r.centerY(), r.width() * 0.85f,
                    Color.argb((26 + 18 * breathe).toInt(), Color.red(color), Color.green(color), Color.blue(color)),
                    Color.argb(0, Color.red(color), Color.green(color), Color.blue(color)),
                    Shader.TileMode.CLAMP)
                rect2.set(r.left - cellSize * 0.55f, r.top - cellSize * 0.55f,
                    r.right + cellSize * 0.55f, r.bottom + cellSize * 0.55f)
                canvas.drawRoundRect(rect2, rad * 1.6f, rad * 1.6f, paintFill)
                paintFill.shader = null
            }

            // glossy colored quadrant
            softShadow(canvas, r, rad, cellSize * 0.06f)
            vGrad(canvas, r, lighten(color, 0.22f), darken(color, 0.16f), paintFill)
            // seams
            paintStroke.strokeWidth = cellSize * 0.05f
            paintStroke.color = Color.argb(115, 255, 255, 255)
            canvas.drawLine(r.left + rad * 0.5f, r.top + 1.4f, r.right - rad * 0.5f, r.top + 1.4f, paintStroke)
            paintStroke.color = Color.argb(80, 0, 0, 0)
            canvas.drawLine(r.left + rad * 0.5f, r.bottom - 1.4f, r.right - rad * 0.5f, r.bottom - 1.4f, paintStroke)
            paintStroke.strokeWidth = cellSize * 0.045f
            paintStroke.color = darken(color, 0.45f)
            canvas.drawRoundRect(r, rad, rad, paintStroke)

            // ivory recessed plate
            val pm = cellSize * 0.55f
            rect2.set(r.left + pm, r.top + pm, r.right - pm, r.bottom - pm)
            val prad = rad * 0.8f
            vGrad(canvas, rect2, WELL_BOT, WELL_TOP, paintFill) // inverted = pressed in
            paintStroke.strokeWidth = cellSize * 0.035f
            paintStroke.color = darken(color, 0.30f)
            canvas.drawRoundRect(rect2, prad, prad, paintStroke)

            // drilled token slots
            Board.baseSlots[p].forEach { (sc, sr) ->
                val x = cx(sc); val y = cy(sr)
                val srR = cellSize * 0.40f
                // hole shadow ring
                paintFill.alpha = 255
                paintFill.shader = RadialGradient(x, y, srR,
                    Color.argb(60, 0, 0, 0), Color.argb(18, 0, 0, 0), Shader.TileMode.CLAMP)
                canvas.drawCircle(x, y, srR, paintFill)
                paintFill.shader = null
                // recessed disc
                paintFill.color = lighten(color, 0.10f)
                canvas.drawCircle(x, y, srR * 0.88f, paintFill)
                paintStroke.strokeWidth = cellSize * 0.06f
                paintStroke.color = darken(color, 0.42f)
                canvas.drawCircle(x, y, srR * 0.88f, paintStroke)
                // rim highlight arc (top-left)
                paintStroke.strokeWidth = cellSize * 0.035f
                paintStroke.color = Color.argb(120, 255, 255, 255)
                rect.set(x - srR * 0.88f, y - srR * 0.88f, x + srR * 0.88f, y + srR * 0.88f)
                canvas.drawArc(rect, 200f, 90f, false, paintStroke)
            }
        }
    }

    // ------------------------------------------------------------------
    // Track / cells
    // ------------------------------------------------------------------

    private fun cellRect(c: Int, r: Int, pad: Float): RectF = RectF(
        boardLeft + c * cellSize + pad,
        boardTop + r * cellSize + pad,
        boardLeft + (c + 1) * cellSize - pad,
        boardTop + (r + 1) * cellSize - pad)

    private fun drawTrack(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        val pad = cellSize * 0.06f
        for (i in 0 until Board.TRACK_LEN) {
            val (c, r) = Board.track[i]
            val ownerStart = Board.startIdx.indexOfFirst { it == i }
            val isSafe = i in Board.safeTrack
            val rect = cellRect(c, r, pad)
            val radius = cellSize * 0.20f
            val base = when {
                ownerStart >= 0 -> playerColor(theme, ownerStart)
                isSafe -> theme.safeCell
                else -> theme.pathCell
            }
            tile3d(canvas, rect, radius, lighten(base, TILE_LIGHT), darken(base, TILE_DARK), theme.cellBorder)
            if (isSafe && ownerStart < 0) {
                drawStar3d(canvas, cx(c.toFloat()), cy(r.toFloat()), cellSize * 0.30f)
            }
        }
        drawChevrons(canvas, theme)
    }

    private fun drawHomeColumns(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        val pad = cellSize * 0.07f
        for (p in 0 until 4) {
            val color = playerColor(theme, p)
            Board.homeColumns[p].forEachIndexed { idx, (c, r) ->
                val rect = cellRect(c, r, pad)
                val radius = cellSize * 0.20f
                // darken slightly toward the center (idx 0 = far end)
                val toward = 0.05f * (5 - idx) / 5f
                tile3d(canvas, rect, radius,
                    lighten(color, 0.30f - toward), darken(color, 0.10f + toward),
                    darken(color, 0.42f))
            }
        }
    }

    // ------------------------------------------------------------------
    // Center
    // ------------------------------------------------------------------

    private fun drawCenter(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        val cx = boardLeft + 7.5f * cellSize
        val cy = boardTop + 7.5f * cellSize
        val half = 1.5f * cellSize
        val path = Path()
        val tips = arrayOf(
            floatArrayOf(cx, cy - half, cx - half, cy - half, cx - half, cy),        // top
            floatArrayOf(cx, cy - half, cx + half, cy - half, cx + half, cy),        // right
            floatArrayOf(cx + half, cy, cx + half, cy + half, cx, cy + half),        // bottom
            floatArrayOf(cx - half, cy, cx, cy + half, cx - half, cy + half)         // left
        )
        for (i in tips.indices) {
            val color = playerColor(theme, i)
            path.reset()
            path.moveTo(tips[i][0], tips[i][1])
            path.lineTo(tips[i][2], tips[i][3])
            path.lineTo(tips[i][4], tips[i][5])
            path.close()
            // gradient toward center = lit from the hub
            val g = RadialGradient(cx, cy, half * 1.4f,
                lighten(color, 0.38f), darken(color, 0.28f), Shader.TileMode.CLAMP)
            paintFill.alpha = 255
            paintFill.shader = g
            canvas.drawPath(path, paintFill)
            paintFill.shader = null
            paintStroke.strokeWidth = cellSize * 0.05f
            paintStroke.color = Color.argb(200, 255, 255, 255)
            canvas.drawPath(path, paintStroke)
        }
        // hub: white disc + gold ring + gold star
        val hr = cellSize * 0.55f
        paintFill.color = Color.WHITE
        canvas.drawCircle(cx, cy, hr, paintFill)
        paintStroke.strokeWidth = cellSize * 0.05f
        paintStroke.color = Color.argb(160, 201, 162, 39)
        canvas.drawCircle(cx, cy, hr, paintStroke)
        drawStar3d(canvas, cx, cy, hr * 0.62f)
    }

    /** Finished tokens park as mini domes inside their center triangle. */
    private fun homeSlot(p: Int, i: Int): Pair<Float, Float> {
        val (dc, dr) = when (p) {
            0 -> 6.92f to 6.92f; 1 -> 8.08f to 6.92f; 2 -> 8.08f to 8.08f; else -> 6.92f to 8.08f
        }
        return cx(dc) + ((i % 2) - 0.5f) * cellSize * 0.30f to
            cy(dr) + ((i / 2) - 0.5f) * cellSize * 0.30f
    }

    // ------------------------------------------------------------------
    // Tokens
    // ------------------------------------------------------------------

    fun updateTokens(t: Array<IntArray>) {
        for (p in 0 until 4) for (i in 0 until 4) tokens[p][i] = t[p][i]
        if (anim.phase == 0) invalidate()
    }

    /**
     * Animate [tokenIdx] of [seat] hopping through [pathSteps].
     * [victims] (from the MoveEvent) stay on their cell until the mover lands,
     * flash, then fly back to their base slot. onDone fires after the last
     * victim lands (or right after the hop if there are no victims).
     */
    fun animateMove(
        seat: Int, tokenIdx: Int, pathSteps: IntArray,
        victims: List<Capture> = emptyList(),
        onDone: (() -> Unit)? = null
    ) {
        if (pathSteps.isEmpty()) { onDone?.invoke(); return }
        val theme = ThemeManager.current
        val vlist = victims.map { c ->
            val (tc, tr) = Board.track[c.cell]
            val (bc, br) = Board.baseSlots[c.victim][c.victimToken]
            Victim(c.victim, c.victimToken,
                cx(tc.toFloat()), cy(tr.toFloat()),
                cx(bc), cy(br),
                playerColor(theme, c.victim))
        }
        anim.phase = 1
        anim.seat = seat
        anim.token = tokenIdx
        anim.path = pathSteps
        anim.t0 = System.nanoTime()
        anim.victims = vlist
        anim.flashed = false
        anim.onDone = onDone
        scheduleFrame()
    }

    fun celebrate(seat: Int) {
        val color = playerColor(ThemeManager.current, seat)
        val ox = boardLeft + 7.5f * cellSize
        val oy = boardTop + 7.5f * cellSize
        for (i in 0 until 80) {
            val angle = Math.random() * Math.PI * 2
            val speed = (0.02 + Math.random() * 0.08).toFloat() * cellSize
            particles.add(Particle.Spark(
                ox, oy,
                (Math.cos(angle) * speed).toFloat(),
                (Math.sin(angle) * speed).toFloat() - 0.05f * cellSize,
                1.0f, if (i % 3 == 0) color else Color.WHITE,
                cellSize * (0.08f + (Math.random() * 0.12).toFloat())))
        }
        particles.add(Particle.Ring(ox, oy, cellSize * 0.4f, cellSize * 0.12f, 1f, color))
        scheduleFrame()
    }

    private fun tokenRestPos(seat: Int, tokenIdx: Int): Pair<Float, Float> {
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
            else -> homeSlot(seat, tokenIdx)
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
        val ang = idx * Math.PI / 3.0
        return (Math.cos(ang) * cellSize * 0.16).toFloat() to (Math.sin(ang) * cellSize * 0.16).toFloat()
    }

    private fun easeOutCubic(t: Float) = 1f - (1f - t) * (1f - t) * (1f - t)
    private fun easeInOutQuad(t: Float) = if (t < 0.5f) 2f * t * t else 1f - (-2f * t + 2).pow2() / 2f
    private fun Float.pow2(): Float = this * this

    /**
     * Current mover position + lift + squash while phase 1 runs.
     * Returns null when the hop is finished (caller should treat mover as resting).
     */
    private fun moverAnimState(): Triple<Float, Float, Float>? {
        if (anim.phase != 1) return null
        val now = System.nanoTime()
        val elapsedMs = (now - anim.t0) / 1_000_000
        val total = anim.path.size
        val done = elapsedMs.toFloat() / anim.stepMs.toFloat()
        if (done >= total) return null
        val idx = done.toInt()
        val fromStep = if (idx == 0) (anim.path[0] - 1).coerceAtLeast(0) else anim.path[idx - 1]
        val toStep = anim.path[idx]
        val frac = easeOutCubic(done - idx)
        val (fc, fr) = if (anim.path[0] == 0 && idx == 0)
            Board.baseSlots[anim.seat][anim.token].let { (a, b) -> a.toFloat() to b.toFloat() }
        else Board.cellFor(anim.seat, fromStep).let { (a, b) -> a.toFloat() to b.toFloat() }
        val (tc, tr) = Board.cellFor(anim.seat, toStep).let { (a, b) -> a.toFloat() to b.toFloat() }
        val x = cx(fc) + (cx(tc) - cx(fc)) * frac
        val y = cy(fr) + (cy(tr) - cy(fr)) * frac
        // parabolic hop lift + squash while airborne
        val lift = sin(Math.PI * (done - idx).coerceIn(0f, 1f)).toFloat()
        return Triple(x, y - cellSize * 0.22f * lift, 1f + 0.10f * lift)
    }

    private fun finishMovePhase() {
        // mover landed: flash victims + start their flight
        if (!anim.flashed) {
            anim.flashed = true
            for (v in anim.victims) {
                for (k in 0 until 12) {
                    val a = Math.random() * Math.PI * 2
                    val sp = (0.03 + Math.random() * 0.06).toFloat() * cellSize
                    particles.add(Particle.Spark(v.fromX, v.fromY,
                        (Math.cos(a) * sp).toFloat(), (Math.sin(a) * sp).toFloat() * 0.7f,
                        0.8f, v.color, cellSize * 0.09f))
                }
                particles.add(Particle.Ring(v.fromX, v.fromY, cellSize * 0.25f, cellSize * 0.09f, 1f, v.color))
            }
        }
        anim.phase = if (anim.victims.isEmpty()) 0 else 2
        if (anim.phase == 0) {
            val cb = anim.onDone
            anim.onDone = null
            cb?.invoke()
        } else {
            // restart clock for the flight phase
            anim.t0 = System.nanoTime()
        }
    }

    private fun victimFlightState(v: Victim): Triple<Float, Float, Float>? {
        if (anim.phase != 2) return null
        val t = ((System.nanoTime() - anim.t0) / 1_000_000).toFloat() / anim.flightMs
        if (t >= 1f) return null
        val e = easeInOutQuad(t.coerceIn(0f, 1f))
        val lift = sin(Math.PI * t.coerceIn(0f, 1f)).toFloat()
        val x = v.fromX + (v.toX - v.fromX) * e
        val y = v.fromY + (v.toY - v.fromY) * e - cellSize * 0.35f * lift
        return Triple(x, y, 1f + 0.08f * lift)
    }

    private fun drawTokens(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        val now = System.nanoTime()
        val mover = moverAnimState()

        // phase transitions
        if (anim.phase == 1 && mover == null) finishMovePhase()
        if (anim.phase == 2 &&
            (System.nanoTime() - anim.t0) / 1_000_000 >= anim.flightMs) {
            anim.phase = 0
            val cb = anim.onDone
            anim.onDone = null
            cb?.invoke()
            invalidate()
        }

        for (p in 0 until 4) {
            if (players.none { it.seat == p }) continue
            val color = if (theme.tokenColors != null) theme.tokenColors[p] else theme.playerColors[p]
            for (i in 0 until 4) {
                var x: Float; var y: Float; var scale = 1f
                val isAnimMover = anim.phase != 0 && anim.seat == p && anim.token == i
                val isVictim = anim.phase != 0 && anim.victims.any { it.seat == p && it.token == i }
                when {
                    isAnimMover && mover != null -> {
                        x = mover.first; y = mover.second; scale = mover.third
                    }
                    isVictim -> {
                        val v = anim.victims.first { it.seat == p && it.token == i }
                        if (anim.phase == 1) {
                            x = v.fromX; y = v.fromY          // still on the track
                        } else {
                            val f = victimFlightState(v)
                            if (f == null) { x = v.toX; y = v.toY }  // landed in base
                            else { x = f.first; y = f.second; scale = f.third }
                        }
                    }
                    else -> {
                        var (rx, ry) = tokenRestPos(p, i)
                        val (ox, oy) = stackOffset(p, i)
                        x = rx + ox; y = ry + oy
                    }
                }

                val isLegal = p == interactiveSeat && i in legalTokens
                val isTurn = p == turnSeat
                val radius = cellSize * 0.36f * (if (isLegal) 1.06f else 1f)

                // pulsing halo for legal moves
                if (isLegal) {
                    val pulse = 0.5f + 0.5f * sin(now / 160_000_000.0 * Math.PI * 2).toFloat()
                    val bounce = 1f + 0.12f * pulse
                    paintFill.alpha = 255
                    paintFill.shader = RadialGradient(x, y, radius * 1.6f,
                        Color.argb((70 + 90 * pulse).toInt(), Color.red(color), Color.green(color), Color.blue(color)),
                        Color.argb(0, Color.red(color), Color.green(color), Color.blue(color)),
                        Shader.TileMode.CLAMP)
                    canvas.drawCircle(x, y, radius * 1.6f * bounce, paintFill)
                    paintFill.shader = null
                }
                if (theme.tokenGlow && !isLegal) {
                    paintFill.alpha = 255
                    paintFill.shader = RadialGradient(x, y, radius * 1.5f,
                        Color.argb(90, Color.red(color), Color.green(color), Color.blue(color)),
                        Color.argb(0, Color.red(color), Color.green(color), Color.blue(color)),
                        Shader.TileMode.CLAMP)
                    canvas.drawCircle(x, y, radius * 1.5f, paintFill)
                    paintFill.shader = null
                }

                drawToken3d(canvas, x, y, radius * scale, color, theme, isTurn, lifted = scale > 1.01f)
            }
        }
    }

    /** Candy-dome token: contact shadow, radial body, rim, specular. */
    private fun drawToken3d(
        canvas: Canvas, x: Float, y: Float, r: Float, color: Int,
        theme: com.lusystem.game.premium.ThemeSpec, isTurn: Boolean, lifted: Boolean
    ) {
        // turn aura: gold breathing ring
        if (isTurn) {
            val now = System.nanoTime()
            val breathe = 0.5f + 0.5f * sin(now / 300_000_000.0 * Math.PI * 2).toFloat()
            paintStroke.strokeWidth = r * 0.09f
            paintStroke.color = Color.argb((90 + 80 * breathe).toInt(), 255, 224, 131)
            canvas.drawCircle(x, y, r * 1.22f, paintStroke)
            paintStroke.strokeWidth = r * 0.06f
            paintStroke.color = Color.argb((70 + 60 * breathe).toInt(), 201, 162, 39)
            canvas.drawCircle(x, y, r * 1.34f, paintStroke)
        }

        // contact shadow (shrinks when lifted)
        val shadowR = r * (if (lifted) 0.80f else 1f)
        paintFill.alpha = 255
        paintFill.shader = RadialGradient(x, y + r * 0.30f, shadowR * 1.15f,
            Color.argb(if (lifted) 36 else 46, 0, 0, 0), Color.argb(0, 0, 0, 0), Shader.TileMode.CLAMP)
        canvas.drawOval(RectF(x - shadowR * 1.2f, y + r * 0.10f, x + shadowR * 1.2f, y + r * 0.52f), paintFill)
        paintFill.shader = null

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
                paintFill.alpha = 255
                paintFill.shader = LinearGradient(x - r, y - r, x + r * 0.6f, y + r,
                    lighten(color, 0.5f), darken(color, 0.4f), Shader.TileMode.CLAMP)
                canvas.drawPath(path, paintFill)
                paintFill.shader = null
                paintStroke.strokeWidth = r * 0.15f
                paintStroke.color = darken(color, 0.5f)
                canvas.drawPath(path, paintStroke)
            }
            "star" -> {
                drawStar3d(canvas, x, y, r * 1.18f, bodyColor = color)
                paintStroke.strokeWidth = r * 0.13f
                paintStroke.color = darken(color, 0.5f)
                drawStarPath(canvas, x, y, r * 1.18f)
                canvas.drawPath(starPath, paintStroke)
            }
            else -> {
                // dome body: radial gradient anchored upper-left
                paintFill.alpha = 255
                paintFill.shader = RadialGradient(
                    x - r * 0.35f, y - r * 0.40f, r * 1.55f,
                    intArrayOf(
                        lighten(color, 0.55f),
                        lighten(color, 0.10f),
                        darken(color, 0.20f),
                        darken(color, 0.38f)),
                    floatArrayOf(0f, 0.42f, 0.75f, 1f),
                    Shader.TileMode.CLAMP)
                canvas.drawCircle(x, y, r, paintFill)
                paintFill.shader = null
                // dark rim
                paintStroke.strokeWidth = r * 0.07f
                paintStroke.color = darken(color, 0.45f)
                canvas.drawCircle(x, y, r * 0.985f, paintStroke)
                // bright turned rim arc top-left
                paintStroke.strokeWidth = r * 0.05f
                paintStroke.color = Color.argb(178, 255, 255, 255)
                rect.set(x - r, y - r, x + r, y + r)
                canvas.drawArc(rect, 195f, 85f, false, paintStroke)
                // specular dot
                paintFill.color = Color.argb(225, 255, 255, 255)
                canvas.drawCircle(x - r * 0.30f, y - r * 0.34f, r * 0.17f, paintFill)
                paintFill.color = Color.argb(110, 255, 255, 255)
                canvas.drawCircle(x - r * 0.05f, y - r * 0.55f, r * 0.08f, paintFill)
            }
        }
    }

    // ------------------------------------------------------------------
    // Chevrons / stars
    // ------------------------------------------------------------------

    /** 3D entry chevrons on the turn-into-column track cells. */
    private fun drawChevrons(canvas: Canvas, theme: com.lusystem.game.premium.ThemeSpec) {
        val cells = arrayOf(
            Triple(0 to 7, 90f, 0),    // red: enter from (0,7), point right
            Triple(7 to 0, 180f, 1),   // green: enter from (7,0), point down
            Triple(14 to 7, 270f, 2),  // yellow: enter from (14,7), point left
            Triple(7 to 14, 0f, 3)     // blue: enter from (7,14), point up
        )
        for ((cell, rot, p) in cells) {
            val (c, r) = cell
            val x = cx(c.toFloat()); val y = cy(r.toFloat())
            val color = playerColor(theme, p)
            val s = cellSize * 0.30f
            canvas.save()
            canvas.rotate(rot, x, y)
            val path = Path()
            path.moveTo(x, y - s)
            path.lineTo(x - s * 0.8f, y + s * 0.55f)
            path.lineTo(x - s * 0.28f, y + s * 0.55f)
            path.lineTo(x, y + s * 0.18f)
            path.lineTo(x + s * 0.28f, y + s * 0.55f)
            path.lineTo(x + s * 0.8f, y + s * 0.55f)
            path.close()
            // gradient + bevel + shadow
            paintFill.shader = LinearGradient(x, y - s, x, y + s * 0.6f,
                lighten(color, 0.35f), darken(color, 0.30f), Shader.TileMode.CLAMP)
            canvas.drawPath(path, paintFill)
            paintFill.shader = null
            paintStroke.strokeWidth = cellSize * 0.03f
            paintStroke.color = Color.argb(96, 255, 255, 255)
            canvas.drawLine(x - s * 0.5f, y - s * 0.75f, x, y - s, paintStroke)
            paintStroke.color = darken(color, 0.5f)
            canvas.drawPath(path, paintStroke)
            canvas.restore()
        }
    }

    private val starPath = Path()

    private fun drawStarPath(canvas: Canvas, x: Float, y: Float, r: Float): Path {
        starPath.reset()
        for (i in 0 until 10) {
            val rad = if (i % 2 == 0) r else r * 0.45f
            val a = -Math.PI / 2 + i * Math.PI / 5
            val px = (x + rad * Math.cos(a)).toFloat()
            val py = (y + rad * Math.sin(a)).toFloat()
            if (i == 0) starPath.moveTo(px, py) else starPath.lineTo(px, py)
        }
        starPath.close()
        return starPath
    }

    /** Metallic gold star for safe cells; [bodyColor] overrides for star-shaped tokens. */
    private fun drawStar3d(canvas: Canvas, x: Float, y: Float, r: Float, bodyColor: Int = -1) {
        // soft glow underneath
        paintFill.alpha = 255
        paintFill.shader = RadialGradient(x, y, r * 1.7f,
            Color.argb(46, 255, 224, 131), Color.argb(0, 201, 162, 39), Shader.TileMode.CLAMP)
        canvas.drawCircle(x, y, r * 1.7f, paintFill)
        paintFill.shader = null
        val top = if (bodyColor == -1) GOLD_HI else lighten(bodyColor, 0.55f)
        val bot = if (bodyColor == -1) GOLD_LO else darken(bodyColor, 0.42f)
        paintFill.alpha = 255
        paintFill.shader = LinearGradient(x - r, y - r, x + r * 0.7f, y + r, top, bot, Shader.TileMode.CLAMP)
        canvas.drawPath(drawStarPath(canvas, x, y, r), paintFill)
        paintFill.shader = null
        paintStroke.strokeWidth = r * 0.10f
        paintStroke.color = if (bodyColor == -1) Color.argb(150, 90, 66, 14) else darken(bodyColor, 0.5f)
        canvas.drawPath(starPath, paintStroke)
        // glint
        paintFill.color = Color.argb(215, 255, 255, 255)
        canvas.drawCircle(x - r * 0.28f, y - r * 0.34f, r * 0.11f, paintFill)
    }

    // ------------------------------------------------------------------
    // Particles
    // ------------------------------------------------------------------

    private fun drawParticles(canvas: Canvas) {
        val iter = particles.iterator()
        while (iter.hasNext()) {
            when (val p = iter.next()) {
                is Particle.Spark -> {
                    p.x += p.vx; p.y += p.vy
                    p.vy += cellSize * 0.004f
                    p.life -= 0.016f
                    if (p.life <= 0f) { iter.remove(); continue }
                    paintFill.color = p.color
                    paintFill.alpha = (255 * p.life.coerceIn(0f, 1f)).toInt()
                    canvas.drawCircle(p.x, p.y, p.size * p.life.coerceAtLeast(0.3f), paintFill)
                }
                is Particle.Ring -> {
                    p.r += p.vr
                    p.life -= 0.030f
                    if (p.life <= 0f) { iter.remove(); continue }
                    paintStroke.strokeWidth = cellSize * 0.05f * p.life
                    paintStroke.color = p.color
                    paintStroke.alpha = (230 * p.life).toInt()
                    canvas.drawCircle(p.x, p.y, p.r, paintStroke)
                }
            }
        }
        paintFill.alpha = 255
        paintStroke.alpha = 255
    }

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_DOWN) return true
        val x = event.x
        val y = event.y
        var best = -1
        var bestD = Float.MAX_VALUE
        if (interactiveSeat in 0..3) {
            for (i in 0 until 4) {
                if (i !in legalTokens) continue
                var (tx, ty) = tokenRestPos(interactiveSeat, i)
                val (ox, oy) = stackOffset(interactiveSeat, i)
                tx += ox; ty += oy
                val d = (tx - x) * (tx - x) + (ty - y) * (ty - y)
                if (d < bestD) { bestD = d; best = i }
            }
        }
        if (best >= 0 && bestD < (cellSize * 1.2f) * (cellSize * 1.2f)) {
            onTokenTap?.invoke(interactiveSeat, best)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    // ------------------------------------------------------------------
    // Color helpers
    // ------------------------------------------------------------------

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

/**
 * Glossy 3D dice: vertical-gradient face, top sheen arc, concave pips,
 * wobble while spinning, settle pop, tap-to-roll.
 */
class DiceView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var value = 6
        set(v) { field = v; invalidate() }
    var faceColor: Int = Color.rgb(252, 252, 255)
        set(v) { field = v; invalidate() }
    var pipColor: Int = Color.rgb(30, 32, 40)
        set(v) { field = v; invalidate() }
    var borderColor: Int = Color.rgb(120, 126, 150)
        set(v) { field = v; invalidate() }
    var spinning = false
        private set

    /** Fired on ACTION_DOWN; GameActivity wires this to the roll path. */
    var onTapped: (() -> Unit)? = null

    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rand = java.util.Random()

    // settle-pop timing
    private var settleT0 = 0L

    private val spinner = object : Runnable {
        override fun run() {
            if (spinning) {
                value = rand.nextInt(6) + 1
                invalidate()
                postDelayed(this, 70)
            }
        }
    }

    fun spin(finalValue: Int, onSettled: (() -> Unit)? = null) {
        spinning = true
        post(spinner)
        postDelayed({
            spinning = false
            value = finalValue
            settleT0 = System.nanoTime()
            invalidate()
            onSettled?.invoke()
        }, 650)
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        val now = System.nanoTime()

        var rot = 0f
        var scale = 1f
        if (spinning) {
            val t = (now / 1_000_000 % 100000).toFloat()
            rot = 12f * sin(t / 70f * Math.PI * 2).toFloat()
            scale = 0.94f + 0.06f * (0.5f + 0.5f * sin(t / 140f * Math.PI * 2).toFloat())
        } else if (settleT0 > 0L) {
            val dt = (now - settleT0) / 1_000_000f
            if (dt < 130f) scale = 1.15f - 0.15f * (dt / 130f)
        }

        val cx = s / 2f
        val cy = s / 2f
        val pad = s * 0.08f
        val rect = RectF(pad, pad, s - pad, s - pad)

        canvas.save()
        canvas.rotate(rot, cx, cy)
        canvas.scale(scale, scale, cx, cy)

        // drop shadow
        paintFill.color = Color.argb(38, 0, 0, 0)
        val sh = s * 0.035f
        canvas.drawRoundRect(RectF(rect.left + sh, rect.top + sh, rect.right + sh, rect.bottom + sh),
            s * 0.22f, s * 0.22f, paintFill)

        // glossy face gradient
        paintFill.alpha = 255
        paintFill.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            lightenC(faceColor, 0.06f), darkenC(faceColor, 0.10f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, s * 0.22f, s * 0.22f, paintFill)
        paintFill.shader = null

        // border
        paintStroke.strokeWidth = s * 0.045f
        paintStroke.color = borderColor
        canvas.drawRoundRect(rect, s * 0.22f, s * 0.22f, paintStroke)

        // top sheen arc
        paintStroke.strokeWidth = s * 0.030f
        paintStroke.color = Color.argb(120, 255, 255, 255)
        canvas.drawArc(RectF(rect.left + s * 0.05f, rect.top + s * 0.05f,
            rect.right - s * 0.05f, rect.bottom - s * 0.45f), 200f, 95f, false, paintStroke)
        // inner bottom shadow
        paintStroke.color = Color.argb(40, 0, 0, 0)
        canvas.drawLine(rect.left + s * 0.1f, rect.bottom - s * 0.06f,
            rect.right - s * 0.1f, rect.bottom - s * 0.06f, paintStroke)

        // pips (concave: dark rim + top-left inner highlight)
        val o = s * 0.22f
        val r = s * 0.085f
        val pipPts: List<Pair<Float, Float>> = when (value) {
            1 -> listOf(cx to cy)
            2 -> listOf((cx - o) to (cy - o), (cx + o) to (cy + o))
            3 -> listOf((cx - o) to (cy - o), cx to cy, (cx + o) to (cy + o))
            4 -> listOf((cx - o) to (cy - o), (cx + o) to (cy - o), (cx - o) to (cy + o), (cx + o) to (cy + o))
            5 -> listOf((cx - o) to (cy - o), (cx + o) to (cy - o), cx to cy, (cx - o) to (cy + o), (cx + o) to (cy + o))
            else -> listOf((cx - o) to (cy - o), (cx + o) to (cy - o), (cx - o) to cy, (cx + o) to cy,
                (cx - o) to (cy + o), (cx + o) to (cy + o))
        }
        for ((px, py) in pipPts) {
            // solid readable pip + concave rim highlight
            paintFill.color = pipColor
            canvas.drawCircle(px, py, r, paintFill)
            paintStroke.strokeWidth = r * 0.30f
            paintStroke.color = Color.argb(60, 255, 255, 255)
            rect2.set(px - r, py - r, px + r, py + r)
            canvas.drawArc(rect2, 200f, 80f, false, paintStroke)
            paintStroke.strokeWidth = r * 0.22f
            paintStroke.color = Color.argb(90, 0, 0, 0)
            canvas.drawArc(rect2, 20f, 80f, false, paintStroke)
        }
        canvas.restore()
    }

    private val rect2 = RectF()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onTapped?.invoke()
        return true
    }

    private fun lightenC(c: Int, f: Float): Int {
        val r = Color.red(c) + (255 - Color.red(c)) * f
        val g = Color.green(c) + (255 - Color.green(c)) * f
        val b = Color.blue(c) + (255 - Color.blue(c)) * f
        return Color.rgb(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
    }

    private fun darkenC(c: Int, f: Float): Int {
        val r = Color.red(c) * (1 - f)
        val g = Color.green(c) * (1 - f)
        val b = Color.blue(c) * (1 - f)
        return Color.rgb(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
    }
}
