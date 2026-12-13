package com.lusystem.game.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lusystem.game.data.HistoryStore
import com.lusystem.game.game.Board
import com.lusystem.game.game.Engine
import com.lusystem.game.game.GEvent
import com.lusystem.game.game.HomeEvent
import com.lusystem.game.game.LegalMove
import com.lusystem.game.game.MatchEndEvent
import com.lusystem.game.game.MatchStartEvent
import com.lusystem.game.game.MoveEvent
import com.lusystem.game.game.NoMoveEvent
import com.lusystem.game.game.PlayerKind
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.game.RollEvent
import com.lusystem.game.game.RuleOptions
import com.lusystem.game.game.ShadowEngine
import com.lusystem.game.game.SkipEvent
import com.lusystem.game.game.TurnEvent
import com.lusystem.game.game.WinEvent
import com.lusystem.game.net.GuestSession
import com.lusystem.game.net.HostHub
import com.lusystem.game.net.HostSession
import com.lusystem.game.net.MatchDriver
import com.lusystem.game.net.NotifyCenter
import com.lusystem.game.net.ServerLink
import com.lusystem.game.premium.ThemeManager
import com.lusystem.game.util.Sounds
import kotlin.concurrent.thread

/** Carries non-parcelable setup between activities (same process). */
object MatchSetup {
    var guestSession: GuestSession? = null
    var localSpecs: List<PlayerSpec>? = null
    var localRules: RuleOptions = RuleOptions()
}

class GameActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())

    private lateinit var board: BoardView
    private lateinit var dice: DiceView
    private lateinit var rollBtn: Button
    private lateinit var statusText: TextView
    private lateinit var seatsRow: LinearLayout
    private lateinit var banner: TextView
    private lateinit var notifCard: LinearLayout
    private lateinit var notifTitle: TextView
    private lateinit var notifBody: TextView
    private lateinit var notifImage: ImageView

    // mode state
    private var mode = MODE_LOCAL
    private var engine: Engine? = null
    private var driver: MatchDriver? = null
    private var guest: GuestSession? = null
    private var shadow = ShadowEngine()
    private val seatNames = HashMap<Int, String>()
    private val seatKinds = HashMap<Int, PlayerKind>()
    private var gameOver = false
    private var moveCount = 0
    private var matchStartMs = 0L

    // input plumbing
    @Volatile private var needRollSeat = -1
    @Volatile private var needMoveSeat = -1
    @Volatile private var legalNow: List<LegalMove> = emptyList()
    private var animLock = false

    private val seatColors = intArrayOf(Color.rgb(228, 58, 62), Color.rgb(46, 160, 78), Color.rgb(240, 180, 41), Color.rgb(42, 108, 210))
    private val seatNamesDefault = arrayOf("Red", "Green", "Yellow", "Blue")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getIntExtra("mode", MODE_LOCAL)
        matchStartMs = System.currentTimeMillis()
        buildUi()
        NotifyCenter.overlayListener = { n -> runOnUiThread { showNotificationCard(n.title, n.body, n.bitmap) } }
        NotifyCenter.bannerListener = { m -> runOnUiThread { showBanner(m) } }
        NotifyCenter.restartListener = { item -> runOnUiThread { restartDialog(item.name, item.id) } }
        ServerLink.sendStatus("playing", force = true)

        when (mode) {
            MODE_LOCAL -> setupLocal()
            MODE_HOST -> setupHost()
            MODE_GUEST -> setupGuest()
        }
    }

    // ------------------------------------------------------------------
    // UI construction (programmatic; no layout XML needed)
    // ------------------------------------------------------------------

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.rgb(16, 18, 26))

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        statusText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(24, 40, 24, 16)
            text = "Starting match..."
        }
        col.addView(statusText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        board = BoardView(this)
        col.addView(board, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        seatsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(seatsRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(28, 12, 28, 40)
        }
        dice = DiceView(this).apply {
            val t = ThemeManager.current
            faceColor = t.diceFace
            pipColor = t.dicePip
            borderColor = t.diceBorder
            onTapped = { onRollTapped() }
        }
        bottom.addView(dice, LinearLayout.LayoutParams(160, 160))
        rollBtn = Button(this).apply {
            text = "ROLL"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            isEnabled = false
            alpha = 0.4f
            setOnClickListener { onRollTapped() }
        }
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.marginStart = 32
        bottom.addView(rollBtn, lp)
        col.addView(bottom, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        banner = TextView(this).apply {
            setTextColor(Color.rgb(16, 18, 26))
            setBackgroundColor(Color.rgb(255, 215, 64))
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(20, 14, 20, 14)
            visibility = View.GONE
        }
        root.addView(col, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(banner, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // server notification overlay
        notifCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(245, 28, 30, 44))
            setPadding(24, 20, 24, 20)
            visibility = View.GONE
        }
        notifTitle = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        }
        notifBody = TextView(this).apply { setTextColor(Color.rgb(200, 205, 220)); textSize = 14f }
        notifImage = ImageView(this).apply {
            adjustViewBounds = true
            setPadding(0, 12, 0, 0)
        }
        notifCard.addView(notifTitle)
        notifCard.addView(notifBody)
        notifCard.addView(notifImage)
        notifCard.setOnClickListener { notifCard.visibility = View.GONE }
        val nlp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        nlp.topMargin = 90
        nlp.marginStart = 30
        nlp.marginEnd = 30
        root.addView(notifCard, nlp)

        setContentView(root)
    }

    // ------------------------------------------------------------------
    // Mode setup
    // ------------------------------------------------------------------

    private fun setupLocal() {
        val specs = MatchSetup.localSpecs ?: run { finish(); return }
        val rules = MatchSetup.localRules
        val eng = Engine(specs, rules, System.currentTimeMillis())
        eng.matchStartEvent()
        engine = eng
        val drv = MatchDriver(eng, driverUi)
        driver = drv
        specs.forEach { seatNames[it.seat] = it.name; seatKinds[it.seat] = it.kind }
        board.players = specs
        board.updateTokens(eng.tokens)
        refreshSeats(specs)
        drv.start()
    }

    private fun setupHost() {
        val session = HostHub.session ?: run { finish(); return }
        session.ui = hostUi
        val eng = session.engine ?: run { finish(); return }
        engine = eng
        driver = session.driver
        eng.players.forEach { seatNames[it.seat] = it.name; seatKinds[it.seat] = it.kind }
        board.players = eng.players
        board.updateTokens(eng.tokens)
        refreshSeats(eng.players)
        // replay anything already emitted (match_start is events[0]; skip it)
        handleEvents(eng.eventsSince(1), animate = false)
        // The driver's first input prompt fired before this activity attached
        // (startActivity is async) — re-request it now that our UI is live.
        session.promptNow()
    }

    private fun setupGuest() {
        val g = MatchSetup.guestSession ?: run { finish(); return }
        guest = g
        shadow = g.shadow
        thread(name = "guest-poll", isDaemon = true) {
            while (!gameOver && !isFinishing) {
                try {
                    val resp = g.statePoll(shadow.seq)
                    if (resp.optBoolean("started")) {
                        val evs = resp.optJSONArray("events") ?: org.json.JSONArray()
                        val parsed = ArrayList<GEvent>()
                        for (i in 0 until evs.length()) parsed.add(GEvent.fromJson(evs.getJSONObject(i)))
                        runOnUiThread { handleEvents(parsed, animate = true) }
                    } else {
                        Thread.sleep(500)
                    }
                } catch (e: Exception) {
                    runOnUiThread { showBanner("Connection lost — retrying...") }
                    Thread.sleep(2500)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Driver / host callbacks
    // ------------------------------------------------------------------

    private val driverUi = object : MatchDriver.Ui {
        override fun onEvents(events: List<GEvent>) = runOnUiThread { handleEvents(events, animate = true) }
        override fun onNeedRoll(seat: Int) = runOnUiThread { pendingRoll(seat) }
        override fun onNeedMove(seat: Int, legal: List<LegalMove>) = runOnUiThread { pendingMove(seat, legal) }
        override fun onMatchOver(placements: List<Int>) = runOnUiThread { showResults(placements) }
    }

    private val hostUi = object : HostSession.HostUi {
        override fun onLobbyChanged(seats: List<PlayerSpec>, statuses: Map<Int, String>) {}
        override fun onEvents(events: List<GEvent>) = runOnUiThread { handleEvents(events, animate = true) }
        override fun onMatchStarted(specs: List<PlayerSpec>, rules: RuleOptions) {}
        override fun onNeedRoll(seat: Int) = runOnUiThread { pendingRoll(seat) }
        override fun onNeedMove(seat: Int, legal: List<LegalMove>) = runOnUiThread { pendingMove(seat, legal) }
        override fun onMatchOver(placements: List<Int>) = runOnUiThread { showResults(placements) }
        override fun onPlayerStatus(seat: Int, status: String) {}
    }

    // ------------------------------------------------------------------
    // Event handling (all modes)
    // ------------------------------------------------------------------

    private fun handleEvents(events: List<GEvent>, animate: Boolean) {
        var lastMove: MoveEvent? = null
        for (e in events) {
            when (e) {
                is MatchStartEvent -> {
                    e.players.forEach { seatNames[it.seat] = it.name; seatKinds[it.seat] = it.kind }
                    board.players = e.players
                    board.updateTokens(currentTokens())
                    refreshSeats(currentEngineLike())
                }
                is TurnEvent -> {
                    board.turnSeat = e.player
                    board.legalTokens = emptySet()
                    board.interactiveSeat = -1
                    statusText.text = "${seatNames[e.player] ?: seatNamesDefault[e.player]}'s turn"
                    clearPendingInput()
                }
                is RollEvent -> {
                    if (animate) {
                        animLock = true
                        dice.spin(e.value) { animLock = false; onDiceSettled(e); flushPendingInput() }
                    } else {
                        dice.value = e.value
                        onDiceSettled(e)
                    }
                    Sounds.play("dice")
                }
                is MoveEvent -> {
                    moveCount++
                    lastMove = e
                }
                is HomeEvent -> Sounds.play("home")
                is NoMoveEvent -> showBanner("${seatNames[e.player]}: no legal move")
                is SkipEvent -> showBanner("${seatNames[e.player]}: skipped (${e.reason})")
                is WinEvent -> {
                    Sounds.play("win")
                    if (animate) board.celebrate(e.player)
                }
                is MatchEndEvent -> {
                    if (mode == MODE_GUEST) showResults(shadow.finished.toList())
                }
                else -> {}
            }
        }
        // apply the final token state after the move animation
        val mv = lastMove
        if (mv != null) {
            board.updateTokens(currentTokens()) // pre-move view state handled below
            if (animate) {
                animLock = true
                board.animateMove(mv.player, mv.token, mv.path, mv.captures) {
                    animLock = false
                    board.updateTokens(currentTokens())
                    if (mv.captures.isNotEmpty()) Sounds.play("capture")
                    flushPendingInput()
                }
                // victims stay on their cell, flash on landing, then fly home
            } else {
                board.updateTokens(currentTokens())
                flushPendingInput()
            }
        } else {
            board.updateTokens(currentTokens())
            flushPendingInput()
        }
        refreshSeats(currentEngineLike())
        // guest: enable ROLL when it's my turn and dice not yet rolled
        if (mode == MODE_GUEST && !gameOver) {
            val g = guest
            if (g != null && shadow.turn == g.playerId && shadow.dice == 0 && !animLock) {
                pendingRoll(g.playerId)
            }
        }
    }

    private fun onDiceSettled(e: RollEvent) {
        // nothing needed; move input arrives via pendingMove / shadow.legal
        if (mode == MODE_GUEST) {
            val legal = shadow.legal
            if (shadow.turn == guest?.playerId && legal.isNotEmpty()) {
                pendingMove(guest!!.playerId, legal)
            }
        }
    }

    private fun currentTokens(): Array<IntArray> = when (mode) {
        MODE_GUEST -> shadow.tokens
        else -> engine?.tokens ?: Array(4) { IntArray(4) { -1 } }
    }

    private fun currentEngineLike(): List<PlayerSpec> = when (mode) {
        MODE_GUEST -> shadow.players
        else -> engine?.players ?: emptyList()
    }

    private fun currentTurnSeat(): Int = when (mode) {
        MODE_GUEST -> shadow.turn
        else -> engine?.turn ?: -1
    }

    private fun currentDice(): Int = when (mode) {
        MODE_GUEST -> shadow.dice
        else -> engine?.dice ?: 0
    }

    // ------------------------------------------------------------------
    // Input plumbing
    // ------------------------------------------------------------------

    private fun pendingRoll(seat: Int) {
        needRollSeat = seat
        if (!animLock) flushPendingInput()
    }

    private fun pendingMove(seat: Int, legal: List<LegalMove>) {
        needMoveSeat = seat
        legalNow = legal
        if (!animLock) flushPendingInput()
    }

    private fun clearPendingInput() {
        needRollSeat = -1
        needMoveSeat = -1
        legalNow = emptyList()
        rollBtn.isEnabled = false
        rollBtn.alpha = 0.4f
    }

    private fun flushPendingInput() {
        if (animLock) return
        val rollSeat = needRollSeat
        if (rollSeat >= 0) {
            rollBtn.isEnabled = true
            rollBtn.alpha = 1f
            rollBtn.text = "ROLL — ${seatNames[rollSeat] ?: seatNamesDefault[rollSeat]}"
            statusText.text = "${seatNames[rollSeat] ?: seatNamesDefault[rollSeat]}: tap ROLL"
            board.legalTokens = emptySet()
            board.interactiveSeat = -1
            return
        }
        val moveSeat = needMoveSeat
        if (moveSeat >= 0 && legalNow.isNotEmpty()) {
            rollBtn.isEnabled = false
            rollBtn.alpha = 0.4f
            board.interactiveSeat = moveSeat
            board.legalTokens = legalNow.map { it.token }.toSet()
            statusText.text = "${seatNames[moveSeat] ?: seatNamesDefault[moveSeat]}: pick a token"
            board.onTokenTap = { s, t -> onTokenTapped(s, t) }
        }
    }

    private fun onRollTapped() {
        val seat = needRollSeat
        if (seat < 0) return
        rollBtn.isEnabled = false
        rollBtn.alpha = 0.4f
        when (mode) {
            MODE_GUEST -> {
                val g = guest ?: return
                thread(isDaemon = true) { g.roll() }
            }
            else -> driver?.hostRoll()
        }
    }

    private fun onTokenTapped(seat: Int, token: Int) {
        board.legalTokens = emptySet()
        board.interactiveSeat = -1
        when (mode) {
            MODE_GUEST -> {
                val g = guest ?: return
                thread(isDaemon = true) { g.move(token) }
            }
            else -> driver?.hostMove(token)
        }
    }

    // ------------------------------------------------------------------
    // Seats UI
    // ------------------------------------------------------------------

    private fun refreshSeats(specs: List<PlayerSpec>) {
        seatsRow.removeAllViews()
        val tokens = currentTokens()
        for (p in 0 until 4) {
            val spec = specs.firstOrNull { it.seat == p }
            val isTurn = currentTurnSeat() == p
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(10, 12, 10, 12)
                background = GradientDrawable().apply {
                    cornerRadius = 28f
                    setColor(when {
                        spec == null -> Color.TRANSPARENT
                        isTurn -> Color.argb(70, 255, 255, 255)
                        else -> Color.argb(38, 255, 255, 255)
                    })
                    if (spec != null) setStroke(
                        if (isTurn) 4 else 2,
                        if (isTurn) seatColors[p] else Color.argb(70, 255, 255, 255))
                }
            }
            val kindTag = when (spec?.kind) {
                PlayerKind.AI -> " (AI)"
                PlayerKind.REMOTE -> " •"
                PlayerKind.LOCAL -> ""
                else -> ""
            }
            val name = TextView(this).apply {
                text = (seatNames[p] ?: seatNamesDefault[p]) + kindTag
                setTextColor(if (spec != null) Color.WHITE else Color.argb(90, 255, 255, 255))
                textSize = 12f
                isAllCaps = false
                setTypeface(typeface, if (isTurn) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
            }
            val home = TextView(this).apply {
                text = if (spec != null) "${tokens[p].count { it == Board.HOME_STEP }}/4 home" else "empty"
                setTextColor(Color.rgb(170, 175, 195))
                textSize = 10f
                gravity = Gravity.CENTER
            }
            val dot = View(this).apply {
                setBackgroundColor(if (isTurn) seatColors[p] else Color.TRANSPARENT)
            }
            card.addView(name)
            card.addView(home)
            card.addView(dot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 8))
            seatsRow.addView(card, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    // ------------------------------------------------------------------
    // Banners / notifications / dialogs
    // ------------------------------------------------------------------

    private fun showBanner(msg: String) {
        banner.text = msg
        banner.visibility = View.VISIBLE
        main.postDelayed({ banner.visibility = View.GONE }, 2600)
    }

    private fun showNotificationCard(title: String, body: String, bitmap: android.graphics.Bitmap?) {
        notifTitle.text = title
        notifBody.text = body
        if (bitmap != null) notifImage.setImageBitmap(bitmap) else notifImage.setImageDrawable(null)
        notifCard.visibility = View.VISIBLE
        main.postDelayed({ notifCard.visibility = View.GONE }, 7000)
        Sounds.play("notify")
    }

    private fun restartDialog(itemName: String, itemId: String) {
        AlertDialog.Builder(this)
            .setTitle("Restart needed")
            .setMessage("The premium item \"$itemName\" was received and installed, but it needs an app restart before you can use it.")
            .setPositiveButton("OK") { d, _ -> d.dismiss() }
            .show()
    }

    private fun showResults(placements: List<Int>) {
        gameOver = true
        ServerLink.sendStatus("finished", force = true)
        recordHistory(placements)
        val sb = StringBuilder()
        placements.forEachIndexed { i, seat ->
            sb.append("${i + 1}. ${seatNames[seat] ?: seatNamesDefault[seat]}\n")
        }
        AlertDialog.Builder(this)
            .setTitle("Match over!")
            .setMessage(sb.toString().trim())
            .setPositiveButton("Back to menu") { d, _ ->
                d.dismiss()
                endMatch()
                finish()
            }
            .setNegativeButton("Keep looking") { d, _ -> d.dismiss() }
            .setOnCancelListener { }
            .show()
    }

    private fun recordHistory(placements: List<Int>) {
        try {
            val modeName = when (mode) {
                MODE_GUEST -> "guest"
                MODE_HOST -> "host"
                else -> "local"
            }
            val mySeat = if (mode == MODE_GUEST) guest?.playerId ?: -1 else 0
            val names = (0 until 4).filter { seatKinds.containsKey(it) }
                .map { seatNames[it] ?: "Seat $it" }
            HistoryStore.addGame(
                modeName, 0, currentEngineLike().size, mySeat,
                myPlace = (placements.indexOf(mySeat) + 1).coerceAtLeast(0),
                placements = placements, playerNames = names,
                coinsDelta = 0, moves = moveCount,
                durationMs = System.currentTimeMillis() - matchStartMs
            )
        } catch (_: Exception) {
        }
    }

    private fun endMatch() {
        driver?.shutdown()
        when (mode) {
            MODE_GUEST -> { guest?.leave(); guest?.close(); MatchSetup.guestSession = null }
            MODE_HOST -> { /* LobbyActivity owns HostHub lifecycle */ }
            else -> {}
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        AlertDialog.Builder(this)
            .setTitle("Leave match?")
            .setMessage(if (mode == MODE_HOST) "Hosting will stop for all players." else "You will leave this match.")
            .setPositiveButton("Leave") { d, _ ->
                d.dismiss()
                endMatch()
                finish()
            }
            .setNegativeButton("Stay") { d, _ -> d.dismiss() }
            .show()
    }

    override fun onDestroy() {
        if (NotifyCenter.overlayListener != null) NotifyCenter.overlayListener = null
        if (NotifyCenter.bannerListener != null) NotifyCenter.bannerListener = null
        if (NotifyCenter.restartListener != null) NotifyCenter.restartListener = null
        super.onDestroy()
    }

    companion object {
        const val MODE_LOCAL = 0
        const val MODE_HOST = 1
        const val MODE_GUEST = 2
    }
}
