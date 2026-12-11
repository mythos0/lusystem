package com.lusystem.game.game

import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * LuSystem Ludo engine.
 *
 * Board: 15x15 grid. 52-cell shared track (clockwise), starts at track indices
 * 0 (Red, top-left), 13 (Green, top-right), 26 (Yellow, bottom-right),
 * 39 (Blue, bottom-left). Safe cells: 4 starts + 4 stars = {0,8,13,21,26,34,39,47}.
 * Token path: 57 steps. step -1 = base; 0..50 on the ring; 51..55 home column;
 * 56 = home (finished).
 */
object Board {
    const val TRACK_LEN = 52
    const val PATH_LEN = 57
    const val HOME_STEP = 56
    const val MAX_PLAYERS = 4

    val colorNames = arrayOf("Red", "Green", "Yellow", "Blue")
    val startIdx = intArrayOf(0, 13, 26, 39)
    val safeTrack = setOf(0, 8, 13, 21, 26, 34, 39, 47)

    val track: Array<Pair<Int, Int>> = buildTrack()

    /** Home column cells (col to row) per player, 5 cells before the center. */
    val homeColumns: Array<List<Pair<Int, Int>>> = arrayOf(
        listOf(1 to 7, 2 to 7, 3 to 7, 4 to 7, 5 to 7),
        listOf(7 to 1, 7 to 2, 7 to 3, 7 to 4, 7 to 5),
        listOf(13 to 7, 12 to 7, 11 to 7, 10 to 7, 9 to 7),
        listOf(7 to 13, 7 to 12, 7 to 11, 7 to 10, 7 to 9)
    )

    /** Base yard slots (col,row) per player, 4 slots inside each 6x6 corner. */
    val baseSlots: Array<List<Pair<Float, Float>>> = arrayOf(
        listOf(1.5f to 1.5f, 3.5f to 1.5f, 1.5f to 3.5f, 3.5f to 3.5f),
        listOf(10.5f to 1.5f, 12.5f to 1.5f, 10.5f to 3.5f, 12.5f to 3.5f),
        listOf(10.5f to 10.5f, 12.5f to 10.5f, 10.5f to 12.5f, 12.5f to 12.5f),
        listOf(1.5f to 10.5f, 3.5f to 10.5f, 1.5f to 12.5f, 3.5f to 12.5f)
    )

    fun trackIndexOf(player: Int, step: Int): Int = (startIdx[player] + step) % TRACK_LEN

    fun cellFor(player: Int, step: Int): Pair<Int, Int> = when {
        step < 0 -> throw IllegalArgumentException("base has no cell")
        step < 51 -> track[trackIndexOf(player, step)]
        step < 56 -> homeColumns[player][step - 51]
        else -> 7 to 7
    }

    fun isSafeStep(player: Int, step: Int): Boolean =
        step >= 51 || (step in 0 until 51 && safeTrack.contains(trackIndexOf(player, step)))

    private fun buildTrack(): Array<Pair<Int, Int>> {
        val cells = ArrayList<Pair<Int, Int>>(TRACK_LEN)
        for (c in 1..5) cells.add(c to 6)            // 0..4
        for (r in 5 downTo 0) cells.add(6 to r)      // 5..10
        cells.add(7 to 0)                            // 11
        for (r in 0..5) cells.add(8 to r)            // 12..17
        for (c in 9..14) cells.add(c to 6)           // 18..23
        cells.add(14 to 7)                           // 24
        for (c in 14 downTo 9) cells.add(c to 8)     // 25..30
        for (r in 9..14) cells.add(8 to r)           // 31..36
        cells.add(7 to 14)                           // 37
        for (r in 14 downTo 9) cells.add(6 to r)     // 38..43
        for (c in 5 downTo 0) cells.add(c to 8)      // 44..49
        cells.add(0 to 7)                            // 50
        cells.add(0 to 6)                            // 51
        require(cells.size == TRACK_LEN) { "track must be $TRACK_LEN cells, was ${cells.size}" }
        return cells.toTypedArray()
    }
}

enum class PlayerKind { EMPTY, LOCAL, REMOTE, AI }

data class PlayerSpec(
    val seat: Int,
    val kind: PlayerKind,
    val name: String,
    val aiLevel: Int = 1
) {
    fun toJson(): JSONObject = JSONObject()
        .put("seat", seat).put("kind", kind.name).put("name", name).put("aiLevel", aiLevel)

    companion object {
        fun fromJson(o: JSONObject) = PlayerSpec(
            o.getInt("seat"),
            PlayerKind.valueOf(o.getString("kind")),
            o.optString("name", "Player"),
            o.optInt("aiLevel", 1)
        )
    }
}

data class RuleOptions(
    val enterOnOne: Boolean = false,       // allow 1 to leave base (default 6 only)
    val tripleSixSkips: Boolean = true,
    val stackSafe: Boolean = true,         // stack of >=2 same color cannot be captured
    val extraOnCapture: Boolean = true,
    val extraOnHome: Boolean = true,
    val continueAfterWin: Boolean = true,
    val turnTimerSec: Int = 0              // 0 = off
) {
    fun toJson(): JSONObject = JSONObject()
        .put("enterOnOne", enterOnOne).put("tripleSixSkips", tripleSixSkips)
        .put("stackSafe", stackSafe).put("extraOnCapture", extraOnCapture)
        .put("extraOnHome", extraOnHome).put("continueAfterWin", continueAfterWin)
        .put("turnTimerSec", turnTimerSec)

    companion object {
        fun fromJson(o: JSONObject) = RuleOptions(
            o.optBoolean("enterOnOne", false), o.optBoolean("tripleSixSkips", true),
            o.optBoolean("stackSafe", true), o.optBoolean("extraOnCapture", true),
            o.optBoolean("extraOnHome", true), o.optBoolean("continueAfterWin", true),
            o.optInt("turnTimerSec", 0)
        )
    }
}

// ---------------------------------------------------------------------------
// Events (single source of truth: the host engine; clients replay them)
// ---------------------------------------------------------------------------

sealed class GEvent(val t: String) {
    var seq: Long = 0

    fun toJson(): JSONObject = fill(JSONObject().put("t", t).put("seq", seq))

    protected abstract fun fill(o: JSONObject): JSONObject

    companion object {
        fun fromJson(o: JSONObject): GEvent {
            val e: GEvent = when (val t = o.getString("t")) {
                "match_start" -> MatchStartEvent(
                    o.getJSONArray("players").let { a -> (0 until a.length()).map { PlayerSpec.fromJson(a.getJSONObject(it)) } },
                    RuleOptions.fromJson(o.getJSONObject("rules")), o.getLong("seed")
                )
                "turn" -> TurnEvent(o.getInt("player"))
                "roll" -> RollEvent(
                    o.getInt("player"), o.getInt("value"), o.optBoolean("six", false),
                    o.optJSONArray("legal")?.let { a -> (0 until a.length()).map {
                        val m = a.getJSONObject(it); LegalMove(m.getInt("token"), m.getInt("from"), m.getInt("to"))
                    } } ?: emptyList()
                )
                "move" -> MoveEvent(
                    o.getInt("player"), o.getInt("token"), o.getInt("from"), o.getInt("to"),
                    o.getJSONArray("path").let { a -> IntArray(a.length()) { a.getInt(it) } },
                    o.optJSONArray("captures")?.let { a -> (0 until a.length()).map {
                        val c = a.getJSONObject(it); Capture(c.getInt("victim"), c.getInt("victimToken"), c.optInt("cell", -1))
                    } } ?: emptyList()
                )
                "no_move" -> NoMoveEvent(o.getInt("player"), o.optString("reason", ""))
                "skip" -> SkipEvent(o.getInt("player"), o.optString("reason", ""))
                "home" -> HomeEvent(o.getInt("player"), o.getInt("token"))
                "extra" -> ExtraEvent(o.getInt("player"), o.optString("reason", ""))
                "win" -> WinEvent(o.getInt("player"), o.getInt("place"))
                "match_end" -> MatchEndEvent()
                "seat_update" -> SeatEvent(
                    o.getJSONArray("seats").let { a -> (0 until a.length()).map { PlayerSpec.fromJson(a.getJSONObject(it)) } }
                )
                else -> throw IllegalArgumentException("unknown event $t")
            }
            e.seq = o.getLong("seq")
            return e
        }
    }
}

data class LegalMove(val token: Int, val from: Int, val to: Int)
data class Capture(val victim: Int, val victimToken: Int, val cell: Int)

class MatchStartEvent(val players: List<PlayerSpec>, val rules: RuleOptions, val seed: Long) : GEvent("match_start") {
    override fun fill(o: JSONObject) = o.put("players", JSONArray(players.map { it.toJson() }))
        .put("rules", rules.toJson()).put("seed", seed)
}
class TurnEvent(val player: Int) : GEvent("turn") {
    override fun fill(o: JSONObject) = o.put("player", player)
}
class RollEvent(val player: Int, val value: Int, val six: Boolean, val legal: List<LegalMove>) : GEvent("roll") {
    override fun fill(o: JSONObject) = o.put("player", player).put("value", value).put("six", six)
        .put("legal", JSONArray(legal.map { JSONObject().put("token", it.token).put("from", it.from).put("to", it.to) }))
}
class MoveEvent(
    val player: Int, val token: Int, val from: Int, val to: Int,
    val path: IntArray, val captures: List<Capture>
) : GEvent("move") {
    override fun fill(o: JSONObject) = o.put("player", player).put("token", token)
        .put("from", from).put("to", to).put("path", JSONArray(path.toList()))
        .put("captures", JSONArray(captures.map { JSONObject().put("victim", it.victim).put("victimToken", it.victimToken).put("cell", it.cell) }))
}
class NoMoveEvent(val player: Int, val reason: String) : GEvent("no_move") {
    override fun fill(o: JSONObject) = o.put("player", player).put("reason", reason)
}
class SkipEvent(val player: Int, val reason: String) : GEvent("skip") {
    override fun fill(o: JSONObject) = o.put("player", player).put("reason", reason)
}
class HomeEvent(val player: Int, val token: Int) : GEvent("home") {
    override fun fill(o: JSONObject) = o.put("player", player).put("token", token)
}
class ExtraEvent(val player: Int, val reason: String) : GEvent("extra") {
    override fun fill(o: JSONObject) = o.put("player", player).put("reason", reason)
}
class WinEvent(val player: Int, val place: Int) : GEvent("win") {
    override fun fill(o: JSONObject) = o.put("player", player).put("place", place)
}
class MatchEndEvent : GEvent("match_end") {
    override fun fill(o: JSONObject) = o
}
class SeatEvent(val seats: List<PlayerSpec>) : GEvent("seat_update") {
    override fun fill(o: JSONObject) = o.put("seats", JSONArray(seats.map { it.toJson() }))
}

// ---------------------------------------------------------------------------
// Engine (authoritative; runs on the host device)
// ---------------------------------------------------------------------------

class Engine(val players: List<PlayerSpec>, val rules: RuleOptions, val seed: Long) {

    val rng = Random(seed)
    val seats: Array<PlayerSpec?> = arrayOfNulls(Board.MAX_PLAYERS)

    /** tokens[p][i] = step (-1 base, 0..50 ring, 51..55 home column, 56 home). */
    val tokens = Array(Board.MAX_PLAYERS) { IntArray(4) { -1 } }
    var turn = -1
    var dice = 0
    var sixStreak = 0
    var seq = 0L
    val finished = mutableListOf<Int>()
    val events = ArrayList<GEvent>()
    var gameOver = false

    init {
        players.forEach { seats[it.seat] = it }
        turn = players.first().seat
    }

    val activePlayers: List<Int> get() = seats.indices.filter { seats[it] != null }

    private fun nextSeq() = ++seq

    private fun emit(e: GEvent): GEvent {
        e.seq = nextSeq()
        events.add(e)
        return e
    }

    fun eventsSince(since: Long): List<GEvent> = events.filter { it.seq > since }

    fun snapshotJson(since: Long): JSONObject {
        val arr = JSONArray()
        eventsSince(since).forEach { arr.put(it.toJson()) }
        return JSONObject().put("seq", seq).put("events", arr)
    }

    fun matchStartEvent(): MatchStartEvent = emit(MatchStartEvent(players, rules, seed)) as MatchStartEvent

    fun isAiTurn(): Boolean = seats[turn]?.kind == PlayerKind.AI

    fun turnEventForCurrent(): TurnEvent = emit(TurnEvent(turn)) as TurnEvent

    /** Roll the dice for the current player. Returns RollEvent (legal moves included). */
    fun roll(): RollEvent {
        check(dice == 0) { "move pending" }
        val v = rng.nextInt(6) + 1
        val isSix = v == 6
        if (isSix) sixStreak++ else sixStreak = 0
        if (isSix && sixStreak >= 3 && rules.tripleSixSkips) {
            sixStreak = 0
            dice = 0
            emit(RollEvent(turn, v, true, emptyList()))
            emit(SkipEvent(turn, "three sixes"))
            advanceTurn()
            emit(TurnEvent(turn))
            return events.last { it is RollEvent } as RollEvent
        }
        dice = v
        val legal = legalMoves()
        val ev = emit(RollEvent(turn, v, isSix, legal)) as RollEvent
        if (legal.isEmpty()) {
            // automatic pass
            emit(NoMoveEvent(turn, "no legal move"))
            dice = 0
            advanceTurn()
            emit(TurnEvent(turn))
        }
        return ev
    }

    data class Move(val token: Int, val from: Int, val to: Int, val captures: List<Capture>)

    fun legalMoves(): List<LegalMove> {
        if (dice == 0) return emptyList()
        val p = turn
        val out = ArrayList<LegalMove>()
        val canEnter = dice == 6 || (rules.enterOnOne && dice == 1)
        for (i in 0 until 4) {
            val s = tokens[p][i]
            if (s == -1) {
                if (canEnter) {
                    val target = 0
                    if (!blockedFor(p, target)) out.add(LegalMove(i, -1, target))
                }
            } else if (s in 0..55) {
                val to = s + dice
                if (to <= Board.HOME_STEP && !blockedFor(p, to)) {
                    out.add(LegalMove(i, s, to))
                }
            }
        }
        return out
    }

    /** A stack of >= 2 opponent tokens on the target ring cell blocks entry. */
    private fun blockedFor(p: Int, step: Int): Boolean {
        if (step > 50) return false // home column is private
        val ti = Board.trackIndexOf(p, step)
        var count = 0
        for (q in activePlayers) {
            if (q == p) continue
            for (j in 0 until 4) {
                val s = tokens[q][j]
                if (s in 0..50 && Board.trackIndexOf(q, s) == ti) count++
            }
        }
        return count >= 2
    }

    internal fun countOnTrack(q: Int, trackIdx: Int): Int {
        var c = 0
        for (j in 0 until 4) {
            val s = tokens[q][j]
            if (s in 0..50 && Board.trackIndexOf(q, s) == trackIdx) c++
        }
        return c
    }

    /** Apply the chosen move for the current player. Returns the emitted events. */
    fun applyMove(tokenIdx: Int): List<GEvent> {
        check(dice != 0) { "roll first" }
        val p = turn
        val from = tokens[p][tokenIdx]
        val legal = legalMoves().firstOrNull { it.token == tokenIdx }
            ?: throw IllegalStateException("illegal move")
        val to = legal.to
        val captures = capturesAtPublic(p, to)

        // build path for animation
        val path = ArrayList<Int>()
        if (from == -1) {
            path.add(0)
        } else {
            for (s in from + 1..to) path.add(s)
        }

        tokens[p][tokenIdx] = to
        captures.forEach { tokens[it.victim][it.victimToken] = -1 }

        val out = ArrayList<GEvent>()
        out.add(emit(MoveEvent(p, tokenIdx, from, to, path.toIntArray(), captures)))

        var extra = false
        var reason = ""
        if (to == Board.HOME_STEP) {
            out.add(emit(HomeEvent(p, tokenIdx)))
            if (rules.extraOnHome) { extra = true; reason = "token home" }
            if (tokens[p].all { it == Board.HOME_STEP }) {
                val place = finished.size + 1
                finished.add(p)
                out.add(emit(WinEvent(p, place)))
                val remaining = activePlayers.filter { it !in finished }
                if (remaining.size <= 1 || !rules.continueAfterWin) {
                    gameOver = true
                    out.add(emit(MatchEndEvent()))
                    dice = 0
                    return out
                }
            }
        }
        if (captures.isNotEmpty() && rules.extraOnCapture) { extra = true; reason = "capture" }
        if (dice == 6) { extra = true; reason = if (reason.isEmpty()) "rolled six" else reason }

        dice = 0

        if (extra) {
            out.add(emit(ExtraEvent(p, reason)))
            out.add(emit(TurnEvent(p)))
        } else {
            sixStreak = 0
            advanceTurn()
            out.add(emit(TurnEvent(turn)))
        }
        return out
    }

    private fun advanceTurn() {
        val act = activePlayers.filter { it !in finished }
        if (act.isEmpty()) { gameOver = true; return }
        var i = act.indexOf(turn)
        i = (i + 1) % act.size
        turn = act[i]
        dice = 0
    }

    fun homeCount(p: Int): Int = tokens[p].count { it == Board.HOME_STEP }
    fun baseCount(p: Int): Int = tokens[p].count { it == -1 }
}

// ---------------------------------------------------------------------------
// Shadow engine (guest side: replays events, never recomputes rules)
// ---------------------------------------------------------------------------

class ShadowEngine {
    val tokens = Array(Board.MAX_PLAYERS) { IntArray(4) { -1 } }
    var players: List<PlayerSpec> = emptyList()
    var rules = RuleOptions()
    var seed = 0L
    var turn = -1
    var dice = 0
    val legal = ArrayList<LegalMove>()
    var seq = 0L
    val finished = mutableListOf<Int>()
    var gameOver = false
    val lastRoll = ArrayList<RollEvent>()
    val listeners = ArrayList<(GEvent) -> Unit>()

    fun addListener(l: (GEvent) -> Unit) { listeners.add(l) }

    fun apply(evJson: JSONObject) {
        val e = GEvent.fromJson(evJson)
        apply(e)
    }

    fun apply(e: GEvent) {
        seq = e.seq
        when (e) {
            is MatchStartEvent -> { players = e.players; rules = e.rules; seed = e.seed; turn = -1 }
            is TurnEvent -> { turn = e.player; dice = 0; legal.clear() }
            is RollEvent -> { dice = e.value; legal.clear(); legal.addAll(e.legal); lastRoll.add(e); if (lastRoll.size > 8) lastRoll.removeAt(0) }
            is MoveEvent -> tokens[e.player][e.token] = e.to
            is WinEvent -> finished.add(e.player)
            is MatchEndEvent -> gameOver = true
            else -> {}
        }
        listeners.forEach { it(e) }
    }

    fun homeCount(p: Int): Int = tokens[p].count { it == Board.HOME_STEP }
}

// ---------------------------------------------------------------------------
// AI
// ---------------------------------------------------------------------------

object Ai {

    /** level 0 = easy (random), 1 = normal (heuristic+noise), 2 = hard (full heuristic). */
    fun choose(engine: Engine, level: Int): LegalMove {
        val moves = engine.legalMoves()
        require(moves.isNotEmpty()) { "AI asked to move with no legal moves" }
        if (moves.size == 1 || level == 0) return moves[engine.rng.nextInt(moves.size)]
        val scored = moves.map { it to score(engine, it, level) }
        if (level == 1) {
            // softmax-ish: pick randomly among top moves with small noise
            val noisy = scored.map { it.first to it.second + engine.rng.nextFloat() * 40f }
            return noisy.maxBy { it.second }.first
        }
        return scored.maxBy { it.second }.first
    }

    private fun score(e: Engine, m: LegalMove, level: Int): Float {
        val p = e.turn
        var s = 0f
        val from = m.from
        val to = m.to

        if (to == Board.HOME_STEP) s += 1000f
        if (to == 0 && from == -1) s += 120f // enter board

        // captures
        val caps = e.capturesAtPublic(p, to)
        if (caps.isNotEmpty()) {
            caps.forEach { c -> s += 420f + 6f * e.tokens[c.victim][c.victimToken].coerceAtLeast(0) }
        }

        // escaping danger
        if (from in 0..50 && !Board.isSafeStep(p, from) && e.threatLevel(p, from) > 0) {
            s += 150f + 40f * (e.tokens[p][m.token].toFloat() / 56f)
        }

        // landing safety
        if (to in 0..50) {
            val safe = Board.isSafeStep(p, to)
            val stack = e.countOwnOnTrackAt(p, to) >= 1
            if (safe) s += 60f
            if (stack) s += 70f
            if (!safe && !stack && level == 2) {
                val t = e.threatLevel(p, to)
                if (t > 0) s -= 170f
            }
        }

        // progress (prefer advancing the leading token in endgame)
        s += 1.6f * to
        if (to in 51..55) s += 80f // in home column
        return s
    }
}

// helpers exposed for AI scoring
fun Engine.capturesAtPublic(p: Int, step: Int): List<Capture> {
    if (step > 50 || step < 0) return emptyList()
    if (Board.isSafeStep(p, step)) return emptyList()
    val ti = Board.trackIndexOf(p, step)
    val res = ArrayList<Capture>()
    for (q in activePlayers) {
        if (q == p) continue
        for (j in 0 until 4) {
            val s = tokens[q][j]
            if (s in 0..50 && Board.trackIndexOf(q, s) == ti) {
                if (rules.stackSafe && countOnTrack(q, ti) >= 2) continue
                res.add(Capture(q, j, ti))
            }
        }
    }
    return res
}

fun Engine.countOwnOnTrackAt(p: Int, step: Int): Int {
    if (step > 50) return 0
    val ti = Board.trackIndexOf(p, step)
    var c = 0
    for (j in 0 until 4) {
        val s = tokens[p][j]
        if (s in 0..50 && Board.trackIndexOf(p, s) == ti) c++
    }
    return c
}

/** >0 if an opponent token could reach this step's track cell with a 1..6 roll. */
fun Engine.threatLevel(p: Int, step: Int): Int {
    if (step > 50) return 0
    val ti = Board.trackIndexOf(p, step)
    if (Board.safeTrack.contains(ti)) return 0
    var threat = 0
    for (q in activePlayers) {
        if (q == p) continue
        for (j in 0 until 4) {
            val s = tokens[q][j]
            if (s in 0..50) {
                val qTi = Board.trackIndexOf(q, s)
                val dist = (ti - qTi + Board.TRACK_LEN) % Board.TRACK_LEN
                if (dist in 1..6) threat++
            }
            if (s == -1 && Board.trackIndexOf(q, 0) == ti) threat++ // could enter onto us
        }
    }
    return threat
}
